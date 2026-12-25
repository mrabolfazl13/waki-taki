"""Admin endpoints (role-gated) + audit log."""
from __future__ import annotations

from datetime import UTC, datetime

from fastapi import APIRouter, Depends, HTTPException, Query, Request, status
from sqlalchemy import func, select
from sqlalchemy.ext.asyncio import AsyncSession

from ..core.config import get_settings
from ..core.flags import effective_flags
from ..deps import get_admin_user, get_db, get_redis, record_audit
from ..floor_control import service as floor
from ..models import (
    AuditLog,
    Channel,
    Device,
    Membership,
    Role,
    SecurityEvent,
    Setting,
    SignupInvite,
    User,
)
from ..schemas import (
    AdminRoleIn,
    AdminSettingsIn,
    AdminSettingsOut,
    SignupInviteCreateIn,
    SignupInviteOut,
    UserOut,
)

router = APIRouter(prefix="/admin", tags=["admin"])


@router.post("/invites", response_model=SignupInviteOut, status_code=201)
async def create_signup_invite(
    body: SignupInviteCreateIn | None = None,
    admin: User = Depends(get_admin_user),
    session: AsyncSession = Depends(get_db),
) -> SignupInviteOut:
    """Mint a single-use signup invite code. The raw code is returned exactly once."""
    from datetime import UTC, datetime, timedelta

    from ..api.auth import _invite_code_hash, _new_invite_code

    code = _new_invite_code()
    ttl = body.ttl_hours if body else 72
    max_uses = body.max_uses if body else 1
    now = datetime.now(UTC)
    invite = SignupInvite(
        code_hash=_invite_code_hash(code),
        created_by=admin.id,
        expires_at=now + timedelta(hours=ttl),
        max_uses=max_uses,
    )
    session.add(invite)
    await session.commit()
    await record_audit(
        session, admin.id, "invite.created", "invite", {"invite_id": invite.id, "max_uses": max_uses}
    )
    return SignupInviteOut(
        id=invite.id,
        created_by=admin.id,
        created_at=now.isoformat(),
        expires_at=invite.expires_at.isoformat(),
        used_count=0,
        max_uses=max_uses,
        code=code,
    )


@router.get("/invites", response_model=list[SignupInviteOut])
async def list_signup_invites(
    admin: User = Depends(get_admin_user),
    session: AsyncSession = Depends(get_db),
    limit: int = Query(default=100, le=500),
) -> list[SignupInviteOut]:
    rows = (await session.scalars(select(SignupInvite).order_by(SignupInvite.created_at.desc()).limit(limit))).all()
    return [
        SignupInviteOut(
            id=i.id,
            created_by=i.created_by,
            created_at=i.created_at.isoformat(),
            expires_at=i.expires_at.isoformat(),
            used_by=i.used_by,
            used_at=i.used_at.isoformat() if i.used_at else None,
            used_count=i.used_count,
            max_uses=i.max_uses,
        )
        for i in rows
    ]


@router.delete("/invites/{invite_id}", status_code=204)
async def revoke_signup_invite(
    invite_id: str,
    admin: User = Depends(get_admin_user),
    session: AsyncSession = Depends(get_db),
) -> None:
    invite = await session.get(SignupInvite, invite_id)
    if invite is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "invite_not_found")
    if invite.used_count > 0:
        raise HTTPException(status.HTTP_410_GONE, "invite_already_used")
    await session.delete(invite)
    await session.commit()
    await record_audit(session, admin.id, "invite.revoked", "invite", {"invite_id": invite_id})


@router.get("/users", response_model=list[UserOut])
async def list_users(
    admin: User = Depends(get_admin_user),
    session: AsyncSession = Depends(get_db),
    limit: int = Query(default=100, le=500),
    offset: int = Query(default=0, ge=0),
) -> list[UserOut]:
    rows = await session.scalars(select(User).offset(offset).limit(limit))
    return [
        UserOut(id=u.id, display_name=u.display_name, role=u.role.value, disabled=u.disabled)
        for u in rows
    ]


@router.post("/users/{user_id}/disable", response_model=UserOut)
async def disable_user(
    user_id: str,
    admin: User = Depends(get_admin_user),
    session: AsyncSession = Depends(get_db),
) -> UserOut:
    user = await session.get(User, user_id)
    if user is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "user_not_found")
    user.disabled = True
    await session.commit()
    await record_audit(session, admin.id, "user.disable", f"user:{user_id}")
    return UserOut(id=user.id, display_name=user.display_name, role=user.role.value, disabled=user.disabled)


@router.post("/users/{user_id}/enable", response_model=UserOut)
async def enable_user(
    user_id: str,
    admin: User = Depends(get_admin_user),
    session: AsyncSession = Depends(get_db),
) -> UserOut:
    user = await session.get(User, user_id)
    if user is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "user_not_found")
    user.disabled = False
    await session.commit()
    await record_audit(session, admin.id, "user.enable", f"user:{user_id}")
    return UserOut(id=user.id, display_name=user.display_name, role=user.role.value, disabled=user.disabled)


@router.post("/roles", response_model=UserOut)
async def set_role(
    body: AdminRoleIn,
    admin: User = Depends(get_admin_user),
    session: AsyncSession = Depends(get_db),
) -> UserOut:
    user = await session.get(User, body.user_id)
    if user is None:
        raise HTTPException(status.HTTP_404_NOT_FOUND, "user_not_found")
    user.role = Role(body.role)
    await session.commit()
    await record_audit(session, admin.id, "user.role", f"user:{body.user_id}", {"role": body.role})
    return UserOut(id=user.id, display_name=user.display_name, role=user.role.value, disabled=user.disabled)


@router.get("/channels")
async def list_all_channels(
    admin: User = Depends(get_admin_user), session: AsyncSession = Depends(get_db)
) -> list[dict]:
    rows = await session.execute(
        select(Channel, func.count().label("members"))
        .join_from(Channel, Membership)
        .where(Channel.deleted_at.is_(None))
        .group_by(Channel.id)
    )
    return [
        {
            "id": c.id,
            "name": c.name,
            "owner_id": c.owner_id,
            "epoch": c.epoch,
            "member_count": count,
            "created_at": c.created_at.isoformat() if c.created_at else None,
        }
        for c, count in rows
    ]


@router.get("/health")
async def admin_health(
    admin: User = Depends(get_admin_user), redis=Depends(get_redis)
) -> dict:
    redis_ok = True
    try:
        await redis.ping()
    except Exception:
        redis_ok = False
    return {"status": "ok", "redis": redis_ok}


@router.get("/audit")
async def get_audit(
    admin: User = Depends(get_admin_user),
    session: AsyncSession = Depends(get_db),
    limit: int = Query(default=100, le=500),
) -> list[dict]:
    rows = await session.scalars(
        select(AuditLog).order_by(AuditLog.id.desc()).limit(limit)
    )
    return [
        {
            "id": r.id,
            "actor_admin_id": r.actor_admin_id,
            "action": r.action,
            "target": r.target,
            "detail": r.detail,
            "created_at": r.created_at.isoformat() if r.created_at else None,
        }
        for r in rows
    ]


@router.get("/security-events")
async def get_security_events(
    admin: User = Depends(get_admin_user),
    session: AsyncSession = Depends(get_db),
    limit: int = Query(default=100, le=500),
) -> list[dict]:
    rows = await session.scalars(
        select(SecurityEvent).order_by(SecurityEvent.id.desc()).limit(limit)
    )
    return [
        {
            "id": r.id,
            "type": r.type,
            "severity": r.severity,
            "channel_id": r.channel_id,
            "user_id": r.user_id,
            "detail": r.detail,
            "created_at": r.created_at.isoformat() if r.created_at else None,
        }
        for r in rows
    ]


# ---------- Dashboard endpoints (memberships, devices, config, settings) ----------

# Operational toggles live in core.flags so other routers can enforce them.
# Only these keys are editable via PUT /admin/settings; unknown keys are rejected.


@router.get("/memberships")
async def list_memberships(
    admin: User = Depends(get_admin_user),
    session: AsyncSession = Depends(get_db),
    limit: int = Query(default=100, le=500),
    offset: int = Query(default=0, ge=0),
) -> list[dict]:
    """Channel memberships with channel + user summary (read-only)."""
    rows = await session.execute(
        select(Membership, Channel.name, User.display_name)
        .join_from(Membership, Channel, Membership.channel_id == Channel.id)
        .join_from(Membership, User, Membership.user_id == User.id)
        .where(Channel.deleted_at.is_(None))
        .offset(offset)
        .limit(limit)
    )
    return [
        {
            "channel_id": m.channel_id,
            "channel_name": channel_name,
            "user_id": m.user_id,
            "user_display_name": display_name,
            "role": m.role.value,
            "joined_at": m.joined_at.isoformat() if m.joined_at else None,
        }
        for m, channel_name, display_name in rows
    ]


@router.get("/devices")
async def list_devices(
    admin: User = Depends(get_admin_user),
    session: AsyncSession = Depends(get_db),
    limit: int = Query(default=100, le=500),
    offset: int = Query(default=0, ge=0),
) -> list[dict]:
    """Registered devices: public metadata only — never key material."""
    rows = await session.scalars(select(Device).offset(offset).limit(limit))
    return [
        {
            "id": d.id,
            "user_id": d.user_id,
            "name": d.name,
            "registered_at": d.registered_at.isoformat() if d.registered_at else None,
            "revoked_at": d.revoked_at.isoformat() if d.revoked_at else None,
        }
        for d in rows
    ]


@router.get("/config")
async def get_config(admin: User = Depends(get_admin_user)) -> dict:
    """Current non-sensitive operational configuration. Never includes secrets."""
    s = get_settings()
    return {
        "auth_rate_limit": s.auth_rate_limit,
        "auth_rate_window_seconds": s.auth_rate_window_seconds,
        "invite_join_rate_limit": s.invite_join_rate_limit,
        "invite_create_rate_limit": s.invite_create_rate_limit,
        "floor_lease_seconds": s.floor_lease_seconds,
        "floor_request_timeout_seconds": s.floor_request_timeout_seconds,
        "floor_rate_limit": s.floor_rate_limit,
        "floor_rate_window_seconds": s.floor_rate_window_seconds,
        "floor_queue_depth": s.floor_queue_depth,
        "max_channel_members": s.max_channel_members,
        "invite_ttl_hours": s.invite_ttl_hours,
        "invite_max_uses": s.invite_max_uses,
        "envelope_ttl_hours": s.envelope_ttl_hours,
        "media_replay_window": s.media_replay_window,
        "access_token_minutes": s.access_token_minutes,
        "refresh_token_days": s.refresh_token_days,
        # Phase 4 WS frame limits use the same per-device fixed window as the
        # floor controller; expose them explicitly so the admin panel can show
        # the real WS limits without guessing from floor_* keys.
        "ws_join_rate_limit": s.floor_rate_limit,
        "ws_join_rate_window_seconds": s.floor_rate_window_seconds,
        "ws_floor_rate_limit": s.floor_rate_limit,
        "ws_floor_rate_window_seconds": s.floor_rate_window_seconds,
    }


def _iso_from_ms(ms: int) -> str | None:
    if ms <= 0:
        return None
    return datetime.fromtimestamp(ms / 1000, UTC).isoformat()


@router.get("/realtime")
async def admin_realtime(
    request: Request,
    admin: User = Depends(get_admin_user),
    session: AsyncSession = Depends(get_db),
    redis=Depends(get_redis),
) -> dict:
    """Live realtime snapshot backed by real state (no inferred metrics).

    - WS connection counts come from the in-process Hub of *this* backend
      instance (the panel labels them as this-instance counts; multi-instance
      fan-out is not guessed).
    - Floor leases/queues come from Redis (`floor:*` / `floorq:*`), the same
      authoritative state the realtime hub enforces.
    """
    s = get_settings()
    hub = getattr(request.app.state, "hub", None)
    now_ms = int(datetime.now(UTC).timestamp() * 1000)

    redis_ok = True
    raw_leases: list[dict] = []
    channel_ids: set[str] = set()
    try:
        keys = sorted([k async for k in redis.scan_iter(match="floor:*")])
    except Exception:
        redis_ok = False
        keys = []
    for raw_key in keys:
        key = raw_key.decode() if isinstance(raw_key, (bytes, bytearray)) else str(raw_key)
        channel_id = key.split(":", 1)[1]
        try:
            state = await redis.hgetall(key)
            queue_length = int(await redis.llen(floor.queue_key(channel_id)))
        except Exception:
            redis_ok = False
            break
        holder = state.get("holder_device_id")
        expires_ms = int(state.get("expires_at_ms") or 0)
        granted_ms = int(state.get("granted_at_ms") or 0)
        remaining_ms = max(0, expires_ms - now_ms)
        if holder and remaining_ms > 0:
            lease_state = "speaking"
        elif holder:
            lease_state = "expired"
        else:
            lease_state = "idle"
        channel_ids.add(channel_id)
        raw_leases.append(
            {
                "channel_id": channel_id,
                "state": lease_state,
                "holder_device_id": holder,
                "lease_expires_at": _iso_from_ms(expires_ms),
                "granted_at": _iso_from_ms(granted_ms),
                "remaining_ms": remaining_ms,
                "queue_length": queue_length,
            }
        )

    hub_channels: list[tuple[str, int]] = []
    if hub is not None:
        for channel_id, conns in hub.channel_conns.items():
            if conns:
                hub_channels.append((channel_id, len(conns)))
                channel_ids.add(channel_id)

    channels: dict[str, dict] = {}
    if channel_ids:
        rows = (
            await session.execute(
                select(Channel.id, Channel.name, Channel.epoch, Channel.enabled).where(
                    Channel.id.in_(channel_ids)
                )
            )
        ).all()
        channels = {
            cid: {"name": name, "epoch": epoch, "enabled": bool(enabled)}
            for cid, name, epoch, enabled in rows
        }

    leases = []
    for lease in raw_leases:
        meta = channels.get(lease["channel_id"], {})
        leases.append(
            {
                **lease,
                "channel_name": meta.get("name"),
                "channel_enabled": meta.get("enabled"),
                "epoch": meta.get("epoch"),
            }
        )
    state_order = {"speaking": 0, "expired": 1, "idle": 2}
    leases.sort(key=lambda item: (state_order.get(item["state"], 9), item["channel_id"]))

    ws_channel_counts = [
        {
            "channel_id": cid,
            "channel_name": channels.get(cid, {}).get("name"),
            "connections": count,
        }
        for cid, count in sorted(hub_channels, key=lambda pair: (-pair[1], pair[0]))
    ]

    return {
        "ws_connections": len(hub.conns) if hub is not None else None,
        "ws_channels": len(ws_channel_counts) if hub is not None else None,
        "ws_channel_counts": ws_channel_counts if hub is not None else None,
        "ws_join_rate_limit": s.floor_rate_limit,
        "ws_join_rate_window_seconds": s.floor_rate_window_seconds,
        "ws_floor_rate_limit": s.floor_rate_limit,
        "ws_floor_rate_window_seconds": s.floor_rate_window_seconds,
        "floor_lease_seconds": s.floor_lease_seconds,
        "floor_queue_depth": s.floor_queue_depth,
        "floor_leases": leases if redis_ok else None,
        "active_floor_count": sum(1 for item in leases if item["state"] == "speaking") if redis_ok else None,
        "redis_ok": redis_ok,
        "checked_at": datetime.now(UTC).isoformat(),
    }


@router.get("/settings", response_model=AdminSettingsOut)
async def get_settings_endpoint(
    admin: User = Depends(get_admin_user), session: AsyncSession = Depends(get_db)
) -> AdminSettingsOut:
    """Effective operational settings (defaults merged with persisted overrides)."""
    return AdminSettingsOut(**await effective_flags(session))


@router.put("/settings", response_model=AdminSettingsOut)
async def put_settings(
    body: AdminSettingsIn,
    admin: User = Depends(get_admin_user),
    session: AsyncSession = Depends(get_db),
) -> AdminSettingsOut:
    """Update operational toggles (admin only). Writes an audit_log entry."""
    changes = body.model_dump(exclude_none=True)
    if not changes:
        raise HTTPException(status.HTTP_422_UNPROCESSABLE_CONTENT, "no settings provided")
    for key, value in changes.items():
        setting = await session.get(Setting, key)
        if setting is None:
            setting = Setting(key=key, value={"value": value})
            session.add(setting)
        else:
            setting.value = {"value": value}
        setting.updated_by = admin.id
    await session.commit()
    await record_audit(session, admin.id, "settings.update", "settings", {"changes": changes})
    return await get_settings_endpoint(admin, session)
