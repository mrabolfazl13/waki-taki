"""WebSocket hub: signaling relay, presence, floor control, binary media relay.

Text frames: {"type": "...", "data": {...}} per ARCHITECTURE.md §6.
Binary media frame: epoch(4) | sender_device_id(16) | seq(4) | ciphertext+tag.
Backend reads ONLY the plaintext header (never stores/decrypts media).
"""
from __future__ import annotations

import asyncio
import base64
import json
import logging
import struct
import uuid
from dataclasses import dataclass, field

from fastapi import WebSocket, WebSocketDisconnect
from sqlalchemy import select

from ..core.config import get_settings
from ..core.ratelimit import check_rate_limit
from ..core.security import TokenError, decode_token
from ..floor_control import service as floor
from ..models import Channel, Device, Membership, User

settings = get_settings()
log = logging.getLogger("securetalk.hub")

INSTANCE_ID = uuid.uuid4().hex

MEDIA_HEADER = struct.Struct(">I16sI")  # epoch, sender device id (16 bytes), seq


@dataclass(eq=False)
class Conn:
    ws: WebSocket
    user_id: str
    role: str
    device_id: str | None = None
    channel_id: str | None = None
    epoch: int | None = None
    # Mirrors the owner-controlled Channel.enabled gate; refreshed on join and
    # on `channel.enabled` events fanned out by the REST toggle.
    enabled: bool = False
    tasks: list = field(default_factory=list)
    # Bounded per-connection outbound media queue + dedicated writer task, so
    # one slow phone on a weak link never head-of-line-blocks other receivers.
    outbox: asyncio.Queue | None = None
    sender_task: asyncio.Task | None = None
    dropped_frames: int = 0


class Hub:
    def __init__(self, redis, session_factory):
        self.redis = redis
        self.session_factory = session_factory
        self.conns: dict[str, Conn] = {}  # device_id -> Conn
        self.channel_conns: dict[str, set[Conn]] = {}  # channel_id -> set[Conn]
        self._floor_cache: dict[str, tuple[float, dict]] = {}  # channel -> (mono_ts, state)
        self._pubsub_task: asyncio.Task | None = None
        self._last_seq_key = "mediaseq:{channel_id}:{device_id}"

    # ---------- per-connection outbound queue & channel index ----------

    def register_conn(self, conn: Conn) -> None:
        """Index [conn] under its channel and ensure its writer task is running."""
        if conn.channel_id:
            self.channel_conns.setdefault(conn.channel_id, set()).add(conn)
        self._ensure_sender(conn)

    def _unregister_conn(self, conn: Conn) -> None:
        if conn.channel_id:
            peers = self.channel_conns.get(conn.channel_id)
            if peers is not None:
                peers.discard(conn)
                if not peers:
                    self.channel_conns.pop(conn.channel_id, None)
        task = conn.sender_task
        if task is not None and not task.done():
            task.cancel()
        conn.sender_task = None

    def _ensure_sender(self, conn: Conn) -> None:
        if conn.outbox is None:
            conn.outbox = asyncio.Queue(maxsize=16)  # 16 x 20 ms = 320 ms ceiling
        if conn.sender_task is None or conn.sender_task.done():
            conn.sender_task = asyncio.create_task(self._conn_sender(conn))

    async def _conn_sender(self, conn: Conn) -> None:
        try:
            while True:
                kind, payload = await conn.outbox.get()
                try:
                    if kind == "bytes":
                        await conn.ws.send_bytes(payload)
                    else:
                        await conn.ws.send_text(payload)
                except asyncio.CancelledError:
                    raise
                except Exception:
                    # Socket dying: `serve()` receive loop will run `_cleanup`.
                    return
        except asyncio.CancelledError:
            pass

    def _enqueue_media(self, conn: Conn, frame: bytes) -> bool:
        if conn.outbox is None or conn.sender_task is None or conn.sender_task.done():
            self._ensure_sender(conn)
        q = conn.outbox
        if q.full():
            # DROP_OLDEST: keep latency bounded on weak links; never close the
            # user's socket just because Wi-Fi dipped (risk-table policy).
            try:
                q.get_nowait()
                conn.dropped_frames += 1
            except asyncio.QueueEmpty:
                pass
        try:
            q.put_nowait(("bytes", frame))
            return True
        except asyncio.QueueFull:
            return False

    # ---------- lifecycle ----------

    async def start(self) -> None:
        if self._pubsub_task is None:
            self._pubsub_task = asyncio.create_task(self._pubsub_loop())

    async def stop(self) -> None:
        for conn in list(self.conns.values()):
            self._unregister_conn(conn)
        task = self._pubsub_task
        if task is not None:
            task.cancel()
            # Await the cancellation: otherwise TestClient's blocking portal
            # waits forever for the pubsub `listen()` task at teardown (Linux).
            try:
                await task
            except asyncio.CancelledError:
                pass
            self._pubsub_task = None

    async def _pubsub_loop(self) -> None:
        while True:
            pubsub = None
            try:
                # Media payloads are base64 strings on the Redis wire, so a
                # single normal pubsub client works with decode_responses=True
                # (real Redis and fakeredis alike). No second client needed.
                pubsub = self.redis.pubsub()
                await pubsub.psubscribe("media:*", "events:*")
                async for message in pubsub.listen():
                    if message["type"] != "pmessage":
                        continue
                    channel = message["channel"]
                    if isinstance(channel, (bytes, bytearray)):
                        channel = bytes(channel).decode(errors="replace")
                    payload = message["data"]
                    if channel.startswith("media:"):
                        await self._on_remote_media(channel.split(":", 1)[1], payload)
                    else:
                        if isinstance(payload, (bytes, bytearray)):
                            payload = bytes(payload).decode(errors="replace")
                        await self._on_channel_event(channel.split(":", 1)[1], payload)
            except asyncio.CancelledError:
                break
            except Exception:
                log.exception("pubsub loop error")
                await asyncio.sleep(1)
            finally:
                if pubsub is not None:
                    try:
                        await pubsub.close()
                    except Exception:
                        pass

    # ---------- channel events (join/leave/epoch from REST) ----------

    async def publish_event(self, channel_id: str, event: dict) -> None:
        await self.redis.publish(f"events:{channel_id}", json.dumps(event))

    async def _on_channel_event(self, channel_id: str, payload: str) -> None:
        event = json.loads(payload)
        revoked_device = event.get("device_id") if event.get("event") == "device_revoked" else None
        if event.get("event") == "channel.enabled":
            self._floor_cache.pop(channel_id, None)
            enabled = bool(event.get("enabled"))
            for conn in list(self.channel_conns.get(channel_id, ())):
                conn.enabled = enabled
            if not enabled:
                await floor.clear_channel(self.redis, channel_id)
                await self._broadcast_floor_state(channel_id)
        if event.get("epoch") is not None:
            # Keep the per-connection epoch cache in lockstep with every event
            # that advances the epoch (epoch_rotated, member_removed, member_left)
            # so the very next media frame is checked against the new epoch.
            try:
                new_epoch = int(event["epoch"])
            except (TypeError, ValueError):
                new_epoch = None
            if new_epoch is not None:
                for conn in list(self.channel_conns.get(channel_id, ())):
                    conn.epoch = new_epoch
        for conn in list(self.channel_conns.get(channel_id, ())):
            if revoked_device and conn.device_id == revoked_device:
                await safe_send(conn.ws, {"type": "error", "data": {"code": "device_revoked"}})
                try:
                    await conn.ws.close(code=4403)
                except Exception:
                    pass
                continue
            await safe_send(conn.ws, {"type": "channel.event", "data": event})

        # Membership removal / voluntary leave: the affected user's sockets must
        # stop receiving media and must no longer hold the floor. Relying only on
        # the REST membership table left live sockets in channel_conns forever.
        if event.get("event") in ("member_removed", "member_left"):
            removed_user = event.get("user_id")
            if removed_user:
                for conn in list(self.channel_conns.get(channel_id, ())):
                    if conn.user_id != removed_user:
                        continue
                    if conn.device_id:
                        nxt = await floor.release_floor(self.redis, channel_id, conn.device_id)
                        if nxt:
                            await self._notify_grant(channel_id, nxt)
                        else:
                            await self._broadcast_floor_state(channel_id)
                    self.channel_conns.get(channel_id, set()).discard(conn)
                    conn.channel_id = None
                    conn.epoch = None
                    conn.enabled = False
                    if conn.device_id:
                        try:
                            await self.redis.srem(f"presence:{channel_id}", conn.device_id)
                        except Exception:
                            pass

    async def _on_remote_media(self, channel_id: str, payload) -> None:
        # payload: base64(instance_id + b"\x00" + frame) — text-safe on the wire.
        try:
            raw = base64.b64decode(payload, validate=True)
        except Exception:
            log.warning("invalid remote media payload on %s", channel_id)
            return
        origin, _, frame = raw.partition(b"\x00")
        if origin.decode(errors="replace") == INSTANCE_ID:
            return  # already fanned out locally
        await self._fanout_media(channel_id, frame, exclude_device=None)

    # ---------- media relay ----------

    async def _fanout_media(self, channel_id: str, frame: bytes, exclude_device: str | None) -> None:
        from ..api.metrics import observe_media

        sent = 0
        for conn in list(self.channel_conns.get(channel_id, ())):
            if conn.device_id != exclude_device and self._enqueue_media(conn, frame):
                sent += 1
        observe_media(sent, sent * len(frame))

    async def handle_media(self, conn: Conn, data: bytes) -> None:
        if len(data) > settings.max_media_frame_bytes:
            await safe_send(conn.ws, {"type": "error", "data": {"code": "media_frame_too_large"}})
            return
        if len(data) < MEDIA_HEADER.size:
            await safe_send(conn.ws, {"type": "error", "data": {"code": "media_frame_too_short"}})
            return
        if conn.channel_id is None or conn.device_id is None:
            await safe_send(conn.ws, {"type": "error", "data": {"code": "not_joined"}})
            return
        if not conn.enabled:
            await safe_send(conn.ws, {"type": "error", "data": {"code": "channel_disabled"}})
            return
        epoch, sender_raw, seq = MEDIA_HEADER.unpack_from(data, 0)
        sender_hex = sender_raw.hex()
        if sender_hex != conn.device_id:
            await safe_send(conn.ws, {"type": "error", "data": {"code": "sender_mismatch"}})
            return
        channel_id = conn.channel_id

        # Epoch enforcement (ARCHITECTURE §3.3): stale ciphertext must never be
        # relayed.  Refresh from DB only when the frame's epoch differs from the
        # cached one (rotation publishes channel.event but media can race it).
        if conn.epoch is None or epoch != conn.epoch:
            async with self.session_factory() as session:
                current = await session.get(Channel, channel_id)
            current_epoch = current.epoch if current is not None else None
            if current_epoch is not None:
                conn.epoch = current_epoch
            if epoch != current_epoch:
                await safe_send(
                    conn.ws,
                    {"type": "error", "data": {
                        "code": "epoch_mismatch", "expected": current_epoch, "received": epoch,
                    }},
                )
                await self._record_security(channel_id, conn.user_id, "media.epoch_mismatch")
                return

        # Floor ownership: only the current floor holder may transmit.
        state = await self._holder_for_media(channel_id)
        if state["holder_device_id"] != conn.device_id:
            await safe_send(conn.ws, {"type": "error", "data": {"code": "floor_not_held"}})
            return

        # Replay window (sliding, per sender, Redis-authoritative).
        # SET key 1 NX EX 600 is a SINGLE ATOMIC Redis command (works on real
        # Redis and fakeredis alike, unlike Lua EVAL which fakeredis lacks), so
        # two concurrent frames with the same `seq` can never both pass.
        seq_key = self._last_seq_key.format(channel_id=channel_id, device_id=conn.device_id)
        window = settings.media_replay_window
        max_row = await self.redis.zrevrange(seq_key, 0, 0, withscores=True)
        max_seq = int(max_row[0][1]) if max_row else 0
        if max_seq and seq <= max_seq - window:
            await safe_send(conn.ws, {"type": "error", "data": {"code": "seq_too_old"}})
            return
        fresh = await self.redis.set(f"{seq_key}:seen:{seq}", "1", nx=True, ex=600)
        if not fresh:
            await safe_send(conn.ws, {"type": "error", "data": {"code": "replay_detected"}})
            await self._record_security(channel_id, conn.user_id, "media.replay")
            return
        pipe = self.redis.pipeline(transaction=False)
        pipe.zadd(seq_key, {seq: seq})
        pipe.zremrangebyscore(seq_key, 0, seq - window)
        pipe.expire(seq_key, 600)
        await pipe.execute()

        await self._fanout_media(channel_id, data, exclude_device=conn.device_id)
        # Cross-instance fan-out (publisher identity prefix avoids echo).
        # base64 keeps binary frames intact even when the Redis connection
        # decodes responses as text.
        wire = base64.b64encode(INSTANCE_ID.encode() + b"\x00" + data).decode("ascii")
        await self.redis.publish(f"media:{channel_id}", wire)

    async def _holder_for_media(self, channel_id: str) -> dict:
        """Short-lived (150 ms) floor-holder cache for the 50 pkt/s media hot path.

        Every local floor mutation invalidates this cache immediately, so the
        common single-instance case never serves a stale holder; multi-instance
        changes propagate via Redis pubsub within at most 150 ms.
        """
        now = asyncio.get_running_loop().time()
        cached = self._floor_cache.get(channel_id)
        if cached is not None and now - cached[0] < 0.15:
            return cached[1]
        state = await floor.floor_state(self.redis, channel_id)
        self._floor_cache[channel_id] = (now, state)
        return state

    async def _record_security(self, channel_id: str, user_id: str, type: str) -> None:
        # Anti-flooding throttle: an attacker replaying the same frame (or sending
        # wrong-epoch frames) can trigger thousands of media packets per second.
        # Persist at most one SecurityEvent per (type, user_id) per 10 seconds;
        # every offending frame still gets its immediate `error` reply above.
        try:
            fresh = await self.redis.set(f"ratelimit:seclog:{type}:{user_id}", "1", nx=True, ex=10)
            if not fresh:
                return
        except Exception:
            # Redis hiccup must never disable security auditing altogether.
            pass
        try:
            async with self.session_factory() as session:
                from ..models import SecurityEvent

                session.add(SecurityEvent(type=type, severity="warning", channel_id=channel_id, user_id=user_id, detail={}))
                await session.commit()
        except Exception:
            log.exception("failed to record security event")

    # ---------- connection handling ----------

    async def serve(self, ws: WebSocket, token: str) -> None:
        await ws.accept()
        try:
            payload = decode_token(settings.jwt_secret, settings.jwt_algorithm, token, "access")
        except TokenError:
            await safe_send(ws, {"type": "error", "data": {"code": "invalid_token"}})
            await ws.close(code=4401)
            return
        async with self.session_factory() as session:
            user = await session.get(User, payload["sub"])
        if user is None or user.disabled:
            await safe_send(ws, {"type": "error", "data": {"code": "account_unavailable"}})
            await ws.close(code=4401)
            return
        conn = Conn(ws=ws, user_id=user.id, role=user.role.value)
        try:
            while True:
                raw = await ws.receive()
                if raw["type"] == "websocket.disconnect":
                    break
                if "bytes" in raw and raw["bytes"] is not None:
                    await self.handle_media(conn, raw["bytes"])
                    continue
                text = raw.get("text")
                if text is None:
                    continue
                if len(text.encode("utf-8", errors="replace")) > settings.max_ws_text_bytes:
                    await safe_send(ws, {"type": "error", "data": {"code": "message_too_large"}})
                    await ws.close(code=4409)
                    break
                try:
                    msg = json.loads(text)
                    mtype, data = msg["type"], msg.get("data") or {}
                except Exception:
                    await safe_send(ws, {"type": "error", "data": {"code": "bad_json"}})
                    continue
                await self.handle_text(conn, mtype, data)
        except WebSocketDisconnect:
            pass
        finally:
            await self._cleanup(conn)

    async def _cleanup(self, conn: Conn) -> None:
        # A newer socket for the same device supersedes this one: tearing down
        # presence/floor here would evict the live session.
        if conn.device_id and self.conns.get(conn.device_id) is not conn:
            self._unregister_conn(conn)
            return
        self._unregister_conn(conn)
        if conn.device_id:
            self.conns.pop(conn.device_id, None)
        self._floor_cache.pop(conn.channel_id or "", None)
        if conn.channel_id and conn.device_id:
            await self.redis.srem(f"presence:{conn.channel_id}", conn.device_id)
            await self.publish_event(
                conn.channel_id,
                {"channel_id": conn.channel_id, "device_id": conn.device_id, "state": "offline"},
            )
            prev = await floor.release_floor(self.redis, conn.channel_id, conn.device_id)
            if prev:
                await self._notify_grant(conn.channel_id, prev)
            else:
                await self._broadcast_floor_state(conn.channel_id)

    async def _allow_ws_frame(self, bucket: str) -> bool:
        """Per-device WS frame rate limit (same fixed-window limiter as REST)."""
        try:
            return await check_rate_limit(
                self.redis,
                bucket,
                settings.floor_rate_limit,
                settings.floor_rate_window_seconds,
            )
        except Exception:
            # A Redis hiccup must not take realtime voice down; the REST/floor
            # layer still enforces its own limits.
            log.exception("ws rate-limit check failed for %s", bucket)
            return True

    async def handle_text(self, conn: Conn, mtype: str, data: dict) -> None:
        if mtype == "ping":
            await safe_send(conn.ws, {"type": "pong", "data": {}})
            return
        if mtype == "join":
            device_key = str(data.get("device_id", "")) or conn.device_id or conn.user_id
            if not await self._allow_ws_frame(f"ws:join:{conn.user_id}:{device_key}"):
                await safe_send(
                    conn.ws,
                    {"type": "error", "data": {"code": "rate_limited", "scope": "join"}},
                )
                await self._record_security(
                    str(data.get("channel_id", "")), conn.user_id, "ws.join_rate_limited"
                )
                return
            await self._handle_join(conn, data)
            return
        if conn.channel_id is None:
            await safe_send(conn.ws, {"type": "error", "data": {"code": "not_joined"}})
            return
        channel_id = conn.channel_id
        if mtype.startswith("signaling."):
            await self._relay_signaling(conn, mtype, data)
        elif mtype == "floor.request":
            device_key = conn.device_id or conn.user_id
            if not await self._allow_ws_frame(f"ws:floor:{channel_id}:{device_key}"):
                await safe_send(
                    conn.ws,
                    {"type": "floor.denied", "data": {
                        "channel_id": channel_id, "reason": "rate_limited",
                        "holder_device_id": None, "queue_position": None,
                    }},
                )
                await self._record_security(
                    channel_id, conn.user_id, "ws.floor_rate_limited"
                )
                return
            await self._floor_request(conn, channel_id, data, override=False)
        elif mtype == "floor.override":
            await self._floor_request(conn, channel_id, data, override=True)
        elif mtype == "floor.release":
            await self._floor_release(conn, channel_id)
        elif mtype == "leave":
            await self._handle_leave(conn, channel_id)
        else:
            await safe_send(conn.ws, {"type": "error", "data": {"code": "unknown_type", "type": mtype}})

    # ---------- join / presence ----------

    async def _handle_join(self, conn: Conn, data: dict) -> None:
        channel_id = str(data.get("channel_id", ""))
        device_id = str(data.get("device_id", ""))
        if not channel_id or not device_id:
            await safe_send(conn.ws, {"type": "error", "data": {"code": "join_requires_ids"}})
            return
        async with self.session_factory() as session:
            device = await session.get(Device, device_id)
            if device is None or device.user_id != conn.user_id or device.revoked_at is not None:
                await safe_send(conn.ws, {"type": "error", "data": {"code": "device_not_owned"}})
                return
            channel = await session.get(Channel, channel_id)
            membership = await session.scalar(
                select(Membership).where(
                    Membership.channel_id == channel_id, Membership.user_id == conn.user_id
                )
            )
        if channel is None or channel.deleted_at is not None or membership is None:
            await safe_send(conn.ws, {"type": "error", "data": {"code": "not_a_member"}})
            await self._record_security(channel_id, conn.user_id, "ws.unauthorized_join")
            return
        conn.device_id = device_id
        conn.channel_id = channel_id
        conn.epoch = channel.epoch
        conn.enabled = bool(channel.enabled)
        # A newer connection for the same device supersedes the old one; the
        # old socket's cleanup will skip presence/floor teardown.
        old = self.conns.get(device_id)
        if old is not None and old is not conn:
            if old.channel_id:
                self.channel_conns.get(old.channel_id, set()).discard(old)
            self._unregister_conn(old)
        self.conns[device_id] = conn
        self.register_conn(conn)
        await self.redis.sadd(f"presence:{channel_id}", device_id)
        await self.redis.hset(
            f"ws:{device_id}", mapping={"instance": INSTANCE_ID, "user_id": conn.user_id}
        )
        await self.publish_event(
            channel_id, {"channel_id": channel_id, "device_id": device_id, "state": "online"}
        )
        members = sorted(await self.redis.smembers(f"presence:{channel_id}"))
        await safe_send(
            conn.ws,
            {
                "type": "joined",
                "data": {"channel_id": channel_id, "device_id": device_id, "epoch": channel.epoch,
                         "enabled": bool(channel.enabled), "present": members},
            },
        )
        await self._broadcast_floor_state(channel_id)

    # ---------- signaling ----------

    async def _relay_signaling(self, conn: Conn, mtype: str, data: dict) -> None:
        target_device = str(data.get("target_device_id", ""))
        target = self.conns.get(target_device)
        # Verify target is in the same channel.
        if target is None or target.channel_id != conn.channel_id:
            await safe_send(conn.ws, {"type": "error", "data": {"code": "target_unavailable"}})
            return
        out = {
            "type": mtype.replace("signaling.", "signaling."),
            "data": {
                "channel_id": conn.channel_id,
                "from_device_id": conn.device_id,
                "sdp": data.get("sdp"),
                "ice": data.get("ice"),
            },
        }
        await safe_send(target.ws, out)

    # ---------- floor ----------

    async def _floor_request(self, conn: Conn, channel_id: str, data: dict, override: bool) -> None:
        device_id = conn.device_id or str(data.get("device_id", ""))
        if not device_id:
            await safe_send(conn.ws, {"type": "error", "data": {"code": "no_device"}})
            return
        if not conn.enabled:
            await safe_send(
                conn.ws,
                {"type": "floor.denied", "data": {
                    "channel_id": channel_id, "reason": "channel_disabled",
                    "holder_device_id": None, "queue_position": None,
                }},
            )
            return
        is_admin = conn.role == "admin"
        if override and not is_admin:
            await safe_send(conn.ws, {"type": "error", "data": {"code": "override_not_allowed"}})
            return
        self._floor_cache.pop(channel_id, None)
        result = await floor.request_floor(
            self.redis, channel_id, device_id, is_admin=is_admin, override=override
        )
        if result.granted:
            from ..api.metrics import observe_floor

            observe_floor(True)
            await safe_send(
                conn.ws,
                {"type": "floor.granted", "data": {
                    "channel_id": channel_id, "holder_device_id": device_id,
                    "lease_expires_ms": result.lease_expires_ms,
                }},
            )
            await self._broadcast_floor_state(channel_id, exclude=device_id)
        else:
            from ..api.metrics import observe_floor

            observe_floor(False)
            await safe_send(
                conn.ws,
                {"type": "floor.denied", "data": {
                    "channel_id": channel_id, "reason": result.reason,
                    "holder_device_id": result.holder_device_id,
                    "queue_position": result.queue_position,
                }},
            )

    async def _handle_leave(self, conn: Conn, channel_id: str) -> None:
        """Explicit WS `leave`: free the floor and detach this socket at once."""
        if conn.channel_id != channel_id:
            await safe_send(conn.ws, {"type": "error", "data": {"code": "not_joined"}})
            return
        if conn.device_id:
            await self._floor_release(conn, channel_id)
        self.channel_conns.get(channel_id, set()).discard(conn)
        conn.channel_id = None
        conn.epoch = None
        conn.enabled = False
        if conn.device_id:
            try:
                await self.redis.srem(f"presence:{channel_id}", conn.device_id)
            except Exception:
                pass
        await self._broadcast_floor_state(channel_id)

    async def _floor_release(self, conn: Conn, channel_id: str) -> None:
        device_id = conn.device_id
        if not device_id:
            return
        self._floor_cache.pop(channel_id, None)
        previous = await floor.floor_state(self.redis, channel_id)
        nxt = await floor.release_floor(self.redis, channel_id, device_id)
        self._floor_cache.pop(channel_id, None)
        released_msg = {
            "type": "floor.released",
            "data": {
                "channel_id": channel_id, "previous_holder": previous.get("holder_device_id"),
            },
        }
        await safe_send(conn.ws, released_msg)
        for c in list(self.conns.values()):
            if c.channel_id == channel_id and c.device_id != device_id:
                await safe_send(c.ws, released_msg)
        if nxt:
            await self._notify_grant(channel_id, nxt)
        else:
            await self._broadcast_floor_state(channel_id)

    async def _notify_grant(self, channel_id: str, device_id: str) -> None:
        lease = await self.redis.hget(floor.floor_key(channel_id), "expires_at_ms")
        target = self.conns.get(device_id)
        if target is not None:
            await safe_send(
                target.ws,
                {"type": "floor.granted", "data": {
                    "channel_id": channel_id, "holder_device_id": device_id,
                    "lease_expires_ms": int(lease) if lease else None,
                }},
            )
        await self._broadcast_floor_state(channel_id)

    async def _broadcast_floor_state(self, channel_id: str, exclude: str | None = None) -> None:
        state = await floor.floor_state(self.redis, channel_id)
        msg = {
            "type": "floor.event",
            "data": {
                "channel_id": channel_id,
                "state": state["state"],
                "holder_device_id": state["holder_device_id"],
            },
        }
        self._floor_cache.pop(channel_id, None)
        for conn in list(self.channel_conns.get(channel_id, ())):
            if conn.device_id != exclude:
                await safe_send(conn.ws, msg)


async def safe_send(ws: WebSocket, payload: dict) -> None:
    try:
        await ws.send_text(json.dumps(payload))
    except Exception:
        pass
