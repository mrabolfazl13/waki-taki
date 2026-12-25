"""WebSocket hub: floor control, presence, signaling relay, binary media relay, replay rejection."""
from __future__ import annotations

import asyncio
import base64
import os
import struct
import uuid

import fakeredis.aioredis
import pytest
from starlette.testclient import TestClient


def _suffix(tc) -> str:
    return getattr(tc, "st_suffix", "")


def _register(tc, name, password="password123"):
    name = f"{name}{_suffix(tc)}"
    r = tc.post("/api/v1/auth/register", json={"display_name": name, "password": password})
    assert r.status_code == 201, r.text
    return r.json()


def _make_device(tc, headers):
    r = tc.post(
        "/api/v1/devices",
        headers=headers,
        json={
            "identity_pubkey": base64.b64encode(b"" * 32).decode(),
            "signing_pubkey": base64.b64encode(b"" * 32).decode(),
            "signed_prekey": base64.b64encode(b"" * 32).decode(),
            "name": "test-device",
        },
    )
    assert r.status_code == 201, r.text
    return r.json()["device_id"]

MEDIA_HEADER = struct.Struct(">I16sI")


@pytest.fixture
def ws():
    # In-memory sqlite (StaticPool) keeps this fast and avoids stale on-disk
    # journals from an interrupted run wedging the next one. When a real
    # DATABASE_URL is provided (CI / local Postgres run), keep it.
    if not os.environ.get("DATABASE_URL"):
        os.environ["ST_DATABASE_URL"] = "sqlite+aiosqlite:///:memory:"

    from app.core.config import get_settings
    from app.db import Base, make_engine, make_sessionmaker
    from app.deps import init_state
    from app.main import create_app

    settings = get_settings()
    engine = make_engine(settings.database_url)
    session_factory = make_sessionmaker(engine)
    if os.environ.get("SECURETALK_TEST_REAL_REDIS") == "1":
        from app.db import make_redis

        redis = make_redis(os.environ.get("ST_REDIS_URL", "redis://127.0.0.1:6379/15"))
    else:
        redis = fakeredis.aioredis.FakeRedis(decode_responses=True)
    init_state(engine, session_factory, redis)
    app = create_app()

    async def _tables():
        async with engine.begin() as conn:
            # drop first: a real Postgres run keeps rows between tests.
            await conn.run_sync(Base.metadata.drop_all)
            await conn.run_sync(Base.metadata.create_all)

    asyncio.run(_tables())
    tc_suffix = uuid.uuid4().hex[:8]
    with TestClient(app) as tc:
        tc.st_suffix = tc_suffix
        yield tc
    asyncio.run(engine.dispose())


def _join_channel_nonadmin(tc: TestClient):
    """Channel created by a NON-admin user (3rd account)."""
    _register(tc, "wsown")
    owner = _register(tc, "nawn")
    member = _register(tc, "nmem")
    h = {"Authorization": f"Bearer {owner['access_token']}"}
    r = tc.post("/api/v1/channels", headers=h, json={"name": "nchan"})
    cid = r.json()["id"]
    tc.patch(f"/api/v1/channels/{cid}", headers=h, json={"enabled": True})
    r = tc.post(f"/api/v1/channels/{cid}/invites", headers=h)
    invite = r.json()["invite_code"]
    r = tc.post(
        f"/api/v1/channels/{cid}/join",
        headers={"Authorization": f"Bearer {member['access_token']}"},
        json={"invite_code": invite},
    )
    assert r.status_code == 200
    owner_dev = _make_device(tc, h)
    member_dev = _make_device(tc, {"Authorization": f"Bearer {member['access_token']}"})
    return {"owner": owner, "member": member, "cid": cid, "owner_dev": owner_dev, "member_dev": member_dev}


def _join_channel(tc: TestClient):
    owner = _register(tc, "wsown")
    member = _register(tc, "wsmember")
    h = {"Authorization": f"Bearer {owner['access_token']}"}
    r = tc.post("/api/v1/channels", headers=h, json={"name": "wschan"})
    cid = r.json()["id"]
    tc.patch(f"/api/v1/channels/{cid}", headers=h, json={"enabled": True})
    r = tc.post(f"/api/v1/channels/{cid}/invites", headers=h)
    invite = r.json()["invite_code"]
    r = tc.post(
        f"/api/v1/channels/{cid}/join",
        headers={"Authorization": f"Bearer {member['access_token']}"},
        json={"invite_code": invite},
    )
    assert r.status_code == 200
    owner_dev = _make_device(tc, h)
    member_dev = _make_device(tc, {"Authorization": f"Bearer {member['access_token']}"})
    return {"owner": owner, "member": member, "cid": cid, "owner_dev": owner_dev, "member_dev": member_dev}


def _recv_until(w, want_type, limit=10):
    """Receive messages until one of want_type arrives; return it."""
    for _ in range(limit):
        m = w.receive_json()
        if m.get("type") in want_type:
            return m
    raise AssertionError(f"never received {want_type}")


def _join_two(ws_conn_owner, ws_conn_member, ctx):
    cid, odev, mdev = ctx["cid"], ctx["owner_dev"], ctx["member_dev"]
    ws_conn_owner.send_json({"type": "join", "data": {"channel_id": cid, "device_id": odev}})
    ws_conn_member.send_json({"type": "join", "data": {"channel_id": cid, "device_id": mdev}})
    # Presence events may be fanned out before `joined` (real Redis timing).
    j1 = _recv_until(ws_conn_owner, {"joined"})
    j2 = _recv_until(ws_conn_member, {"joined"})
    assert j1["type"] == "joined" and j2["type"] == "joined"


class TestChannelEnabledGate:
    def test_ptt_blocked_until_owner_opens_channel(self, ws):
        """New channels are closed: floor and media are rejected until PATCH enabled."""
        owner = _register(ws, "gateown")
        member = _register(ws, "gatemem")
        oh = {"Authorization": f"Bearer {owner['access_token']}"}
        mh = {"Authorization": f"Bearer {member['access_token']}"}
        r = ws.post("/api/v1/channels", headers=oh, json={"name": "gatechan"})
        assert r.status_code == 201 and r.json()["enabled"] is False, r.text
        cid = r.json()["id"]
        invite = ws.post(f"/api/v1/channels/{cid}/invites", headers=oh).json()["invite_code"]
        assert ws.post(
            f"/api/v1/channels/{cid}/join", headers=mh, json={"invite_code": invite}
        ).status_code == 200
        odev, mdev = _make_device(ws, oh), _make_device(ws, mh)

        with ws.websocket_connect(f"/ws?token={owner['access_token']}") as w1, \
             ws.websocket_connect(f"/ws?token={member['access_token']}") as w2:
            _join_two(w1, w2, {"cid": cid, "owner_dev": odev, "member_dev": mdev})
            w2.send_json({"type": "floor.request", "data": {"channel_id": cid}})
            denied = _recv_until(w2, {"floor.denied"})
            assert denied["data"]["reason"] == "channel_disabled"

            w1.send_bytes(MEDIA_HEADER.pack(1, bytes.fromhex(odev), 1) + b"closed")
            err = _recv_until(w1, {"error"})
            assert err["data"]["code"] == "channel_disabled"

            # Only the owner may open it; the change reaches live sockets.
            assert ws.patch(
                f"/api/v1/channels/{cid}", headers=mh, json={"enabled": True}
            ).status_code == 403
            assert ws.patch(
                f"/api/v1/channels/{cid}", headers=oh, json={"enabled": True}
            ).status_code == 200
            _recv_until(w1, {"channel.event"})
            w1.send_json({"type": "floor.request", "data": {"channel_id": cid}})
            granted = _recv_until(w1, {"floor.granted", "floor.denied"})
            assert granted["type"] == "floor.granted"

    def test_disabling_channel_clears_floor(self, ws):
        ctx = _join_channel(ws)
        cid, odev = ctx["cid"], ctx["owner_dev"]
        oh = {"Authorization": f"Bearer {ctx['owner']['access_token']}"}
        with ws.websocket_connect(f"/ws?token={ctx['owner']['access_token']}") as w1:
            w1.send_json({"type": "join", "data": {"channel_id": cid, "device_id": odev}})
            _recv_until(w1, {"joined"})
            w1.send_json({"type": "floor.request", "data": {"channel_id": cid}})
            _recv_until(w1, {"floor.granted"})
            assert ws.patch(
                f"/api/v1/channels/{cid}", headers=oh, json={"enabled": False}
            ).status_code == 200
            _recv_until(w1, {"channel.event"})
            w1.send_json({"type": "floor.request", "data": {"channel_id": cid}})
            denied = _recv_until(w1, {"floor.denied"})
            assert denied["data"]["reason"] == "channel_disabled"


class TestFloorControl:
    def test_single_speaker_and_denial(self, ws):
        ctx = _join_channel(ws)
        cid, odev, mdev = ctx["cid"], ctx["owner_dev"], ctx["member_dev"]
        with ws.websocket_connect(f"/ws?token={ctx['owner']['access_token']}") as w1, \
             ws.websocket_connect(f"/ws?token={ctx['member']['access_token']}") as w2:
            _join_two(w1, w2, ctx)
            w1.send_json({"type": "floor.request", "data": {"channel_id": cid}})
            m = _recv_until(w1, {"floor.granted", "floor.denied"})
            assert m["type"] == "floor.granted"
            w2.send_json({"type": "floor.request", "data": {"channel_id": cid}})
            m = _recv_until(w2, {"floor.granted", "floor.denied"})
            assert m["type"] == "floor.denied" and m["data"]["reason"] == "busy"
            w1.send_json({"type": "floor.release", "data": {"channel_id": cid}})
            m = _recv_until(w2, {"floor.released"})
            assert m["data"]["previous_holder"] == odev
            w2.send_json({"type": "floor.request", "data": {"channel_id": cid}})
            m = _recv_until(w2, {"floor.granted", "floor.denied"})
            assert m["type"] == "floor.granted"

    def test_admin_override_denied_for_non_admin(self, ws):
        ctx = _join_channel_nonadmin(ws)
        cid = ctx["cid"]
        with ws.websocket_connect(f"/ws?token={ctx['owner']['access_token']}") as w1, \
             ws.websocket_connect(f"/ws?token={ctx['member']['access_token']}") as w2:
            _join_two(w1, w2, ctx)
            w2.send_json({"type": "floor.request", "data": {"channel_id": cid}})
            _recv_until(w2, {"floor.granted", "floor.denied"})
            w1.send_json({"type": "floor.override", "data": {"channel_id": cid}})
            m = _recv_until(w1, {"error"})
            assert m["data"]["code"] == "override_not_allowed"

    def test_admin_override_granted_for_admin(self, ws):
        # 'wsown' is the first account in this DB -> bootstrap admin
        ctx = _join_channel(ws)
        cid, odev = ctx["cid"], ctx["owner_dev"]
        with ws.websocket_connect(f"/ws?token={ctx['owner']['access_token']}") as w1, \
             ws.websocket_connect(f"/ws?token={ctx['member']['access_token']}") as w2:
            _join_two(w1, w2, ctx)
            w2.send_json({"type": "floor.request", "data": {"channel_id": cid}})
            _recv_until(w2, {"floor.granted", "floor.denied"})
            w1.send_json({"type": "floor.override", "data": {"channel_id": cid}})
            m = _recv_until(w1, {"floor.granted"})
            assert m["data"]["holder_device_id"] == odev

    def test_unauthorized_join_rejected(self, ws):
        ctx = _join_channel(ws)
        outsider = _register(ws, "wsout")
        with ws.websocket_connect(f"/ws?token={outsider['access_token']}") as w:
            w.send_json({"type": "join", "data": {"channel_id": ctx["cid"], "device_id": ctx["owner_dev"]}})
            m = w.receive_json()
            assert m["type"] == "error" and m["data"]["code"] == "device_not_owned"

    def test_floor_rate_limit(self, ws):
        ctx = _join_channel(ws)
        cid = ctx["cid"]
        with ws.websocket_connect(f"/ws?token={ctx['owner']['access_token']}") as w1, \
             ws.websocket_connect(f"/ws?token={ctx['member']['access_token']}") as w2:
            _join_two(w1, w2, ctx)
            reasons = []
            for i in range(12):
                w2.send_json({"type": "floor.request", "data": {"channel_id": cid}})
                m = _recv_until(w2, {"floor.granted", "floor.denied"})
                if m["type"] == "floor.denied":
                    reasons.append(m["data"]["reason"])
                else:
                    # release so subsequent requests are not just "busy"
                    w2.send_json({"type": "floor.release", "data": {"channel_id": cid}})
                    _recv_until(w2, {"floor.released"})
            assert "rate_limited" in reasons


class TestMediaRelay:
    def test_relay_fanout_and_replay_rejection(self, ws):
        ctx = _join_channel(ws)
        cid, odev, mdev = ctx["cid"], ctx["owner_dev"], ctx["member_dev"]
        with ws.websocket_connect(f"/ws?token={ctx['owner']['access_token']}") as w1, \
             ws.websocket_connect(f"/ws?token={ctx['member']['access_token']}") as w2:
            _join_two(w1, w2, ctx)
            w1.send_json({"type": "floor.request", "data": {"channel_id": cid}})
            m = _recv_until(w1, {"floor.granted", "floor.denied"})
            assert m["type"] == "floor.granted"
            while True:  # drain presence/floor broadcasts until floor shows our speaker
                m = w2.receive_json()
                if m["type"] == "floor.event" and m["data"]["state"] == "speaking":
                    break
            w1.send_bytes(MEDIA_HEADER.pack(1, bytes.fromhex(odev), 1) + b"frame1")
            frame = w2.receive_bytes()
            epoch, sender, seq = MEDIA_HEADER.unpack_from(frame, 0)
            assert epoch == 1 and sender == bytes.fromhex(odev) and seq == 1
            assert frame.endswith(b"frame1")
            w1.send_bytes(MEDIA_HEADER.pack(1, bytes.fromhex(odev), 1) + b"frame1")
            m = w1.receive_json()
            assert m["type"] == "error" and m["data"]["code"] == "replay_detected"
            w2.send_bytes(MEDIA_HEADER.pack(1, bytes.fromhex(mdev), 1) + b"sneaky")
            m = w2.receive_json()
            assert m["type"] == "error" and m["data"]["code"] == "floor_not_held"

    def test_stale_epoch_rejected(self, ws):
        ctx = _join_channel(ws)
        cid, odev = ctx["cid"], ctx["owner_dev"]
        rotator = {"Authorization": f"Bearer {ctx['owner']['access_token']}"}
        assert ws.post(f"/api/v1/channels/{cid}/epoch/rotate", headers=rotator).json()["epoch"] == 2
        with ws.websocket_connect(f"/ws?token={ctx['owner']['access_token']}") as w1, \
             ws.websocket_connect(f"/ws?token={ctx['member']['access_token']}") as w2:
            _join_two(w1, w2, ctx)
            w1.send_json({"type": "floor.request", "data": {"channel_id": cid}})
            _recv_until(w1, {"floor.granted"})
            # Frame claims epoch 1 while the channel is at epoch 2.
            w1.send_bytes(MEDIA_HEADER.pack(1, bytes.fromhex(odev), 1) + b"stale")
            m = _recv_until(w1, {"error"})
            assert m["data"]["code"] == "epoch_mismatch"
            assert m["data"]["expected"] == 2

    def test_signaling_relay(self, ws):
        ctx = _join_channel(ws)
        cid, odev, mdev = ctx["cid"], ctx["owner_dev"], ctx["member_dev"]
        with ws.websocket_connect(f"/ws?token={ctx['owner']['access_token']}") as w1, \
             ws.websocket_connect(f"/ws?token={ctx['member']['access_token']}") as w2:
            _join_two(w1, w2, ctx)
            w1.send_json({"type": "signaling.offer", "data": {"target_device_id": mdev, "sdp": "v=0..."}})
            m = _recv_until(w2, {"signaling.offer"})
            assert m["type"] == "signaling.offer"
            assert m["data"]["from_device_id"] == odev and m["data"]["sdp"] == "v=0..."

    def test_invalid_token_rejected(self, ws):
        with ws.websocket_connect("/ws?token=garbage") as w:
            m = w.receive_json()
            assert m["type"] == "error" and m["data"]["code"] == "invalid_token"


class TestTransportLimits:
    def test_oversized_media_and_text_frames_rejected(self, ws):
        ctx = _join_channel(ws)
        with ws.websocket_connect(f"/ws?token={ctx['owner']['access_token']}") as w:
            w.send_json({"type": "join", "data": {"channel_id": ctx["cid"], "device_id": ctx["owner_dev"]}})
            assert _recv_until(w, {"joined"})["type"] == "joined"
            from app.core.config import get_settings

            s = get_settings()
            w.send_bytes(b"z" * (s.max_media_frame_bytes + 1))
            m = _recv_until(w, {"error"})
            assert m["data"]["code"] == "media_frame_too_large"

            w.send_text('{"type":"ping","data":{"pad":"' + "x" * (s.max_ws_text_bytes + 1) + '"}}')
            m = _recv_until(w, {"error"})
            assert m["data"]["code"] == "message_too_large"


class TestDeviceRevocation:
    def test_revoked_device_is_disconnected_and_cannot_transmit(self, ws):
        ctx = _join_channel(ws)
        auth = {"Authorization": f"Bearer {ctx['owner']['access_token']}"}
        with ws.websocket_connect(f"/ws?token={ctx['owner']['access_token']}") as w:
            w.send_json({"type": "join", "data": {"channel_id": ctx["cid"], "device_id": ctx["owner_dev"]}})
            assert _recv_until(w, {"joined"})["type"] == "joined"
            r = ws.delete(f"/api/v1/devices/{ctx['owner_dev']}", headers=auth)
            assert r.status_code == 204
            m = _recv_until(w, {"error"})
            assert m["data"]["code"] == "device_revoked"
            # Device is gone from the roster as well.
            r = ws.get("/api/v1/devices", headers=auth)
            assert r.json() == []

class TestWSLeave:
    def test_leave_releases_floor_and_detaches_socket(self, ws):
        ctx = _join_channel(ws)
        cid, odev = ctx["cid"], ctx["owner_dev"]
        with ws.websocket_connect(f"/ws?token={ctx['owner']['access_token']}") as w:
            w.send_json({"type": "join", "data": {"channel_id": cid, "device_id": odev}})
            assert _recv_until(w, {"joined"})["type"] == "joined"
            w.send_json({"type": "floor.request", "data": {"channel_id": cid}})
            assert _recv_until(w, {"floor.granted", "floor.denied"})["type"] == "floor.granted"

            w.send_json({"type": "leave", "data": {"channel_id": cid}})
            released = _recv_until(w, {"floor.released"}, limit=20)
            assert released["type"] == "floor.released"

            # The socket is detached immediately and can no longer send media
            # until it explicitly re-joins.
            w.send_bytes(MEDIA_HEADER.pack(1, bytes.fromhex(odev), 1) + b"after-leave")
            err = _recv_until(w, {"error"}, limit=10)
            assert err["data"]["code"] == "not_joined"


class TestWSFrameRateLimits:
    def test_join_frame_rate_limit_is_ten_per_ten_seconds_per_device(self, ws):
        ctx = _join_channel(ws)
        cid, odev = ctx["cid"], ctx["owner_dev"]
        with ws.websocket_connect(f"/ws?token={ctx['owner']['access_token']}") as w:
            for i in range(10):
                w.send_json({"type": "join", "data": {"channel_id": cid, "device_id": odev}})
                joined = _recv_until(w, {"joined"}, limit=200)
                assert joined["type"] == "joined", f"join #{i + 1} should be allowed"
            w.send_json({"type": "join", "data": {"channel_id": cid, "device_id": odev}})
            m = _recv_until(w, {"error"}, limit=200)
            assert m["data"]["code"] == "rate_limited"
            assert m["data"]["scope"] == "join"

            # Another device still has its own bucket.
            mdev = ctx["member_dev"]
            w2_token = ctx["member"]["access_token"]
        with ws.websocket_connect(f"/ws?token={w2_token}") as w2:
            w2.send_json({"type": "join", "data": {"channel_id": cid, "device_id": mdev}})
            assert _recv_until(w2, {"joined"})["type"] == "joined"

    def test_floor_request_rate_limit_is_ten_per_ten_seconds_per_device(self, ws):
        ctx = _join_channel(ws)
        cid, odev, mdev = ctx["cid"], ctx["owner_dev"], ctx["member_dev"]
        with ws.websocket_connect(f"/ws?token={ctx['owner']['access_token']}") as w1, \
             ws.websocket_connect(f"/ws?token={ctx['member']['access_token']}") as w2:
            _join_two(w1, w2, ctx)
            for i in range(10):
                w1.send_json({"type": "floor.request", "data": {"channel_id": cid}})
                m = _recv_until(w1, {"floor.granted", "floor.denied"}, limit=200)
                assert m["type"] == "floor.granted", f"floor request #{i + 1}: {m}"
                w1.send_json({"type": "floor.release", "data": {"channel_id": cid}})
                _recv_until(w1, {"floor.released"}, limit=200)

            w1.send_json({"type": "floor.request", "data": {"channel_id": cid}})
            denied = _recv_until(w1, {"floor.granted", "floor.denied"}, limit=200)
            assert denied["type"] == "floor.denied"
            assert denied["data"]["reason"] == "rate_limited"

            # Per-device bucket: w2 is unaffected (drain the floor.event
            # broadcasts queued while w1 exercised its own bucket first).
            w2.send_json({"type": "floor.request", "data": {"channel_id": cid}})
            other = _recv_until(w2, {"floor.granted", "floor.denied"}, limit=200)
            assert other["type"] == "floor.granted"


class TestEpochChangeBetweenFrames:
    def test_epoch_rotation_mid_stream_rejects_old_epoch_and_relays_new_epoch(self, ws):
        ctx = _join_channel(ws)
        cid, odev, mdev = ctx["cid"], ctx["owner_dev"], ctx["member_dev"]
        rotator = {"Authorization": f"Bearer {ctx['owner']['access_token']}"}
        with ws.websocket_connect(f"/ws?token={ctx['owner']['access_token']}") as w1, \
             ws.websocket_connect(f"/ws?token={ctx['member']['access_token']}") as w2:
            _join_two(w1, w2, ctx)
            w1.send_json({"type": "floor.request", "data": {"channel_id": cid}})
            assert _recv_until(w1, {"floor.granted", "floor.denied"})["type"] == "floor.granted"
            while True:
                m = w2.receive_json()
                if m["type"] == "floor.event" and m["data"]["state"] == "speaking":
                    break

            # First frame at epoch 1 is valid and relayed.
            w1.send_bytes(MEDIA_HEADER.pack(1, bytes.fromhex(odev), 1) + b"epoch1")
            first = w2.receive_bytes()
            assert first.endswith(b"epoch1")

            # Channel epoch rotates to 2 between two frames on the same socket.
            assert ws.post(f"/api/v1/channels/{cid}/epoch/rotate", headers=rotator).json()["epoch"] == 2
            _recv_until(w2, {"channel.event"})
            _recv_until(w1, {"channel.event"})

            # Next frame still carries epoch 1 -> rejected, never relayed.
            w1.send_bytes(MEDIA_HEADER.pack(1, bytes.fromhex(odev), 2) + b"stale-epoch1")
            err = _recv_until(w1, {"error"})
            assert err["data"]["code"] == "epoch_mismatch"
            assert err["data"]["expected"] == 2
            assert err["data"]["received"] == 1

            # A frame carrying the new epoch is accepted and relayed.
            w1.send_bytes(MEDIA_HEADER.pack(2, bytes.fromhex(odev), 3) + b"epoch2")
            fresh = w2.receive_bytes()
            epoch, sender, seq = MEDIA_HEADER.unpack_from(fresh, 0)
            assert epoch == 2 and sender == bytes.fromhex(odev) and seq == 3
            assert fresh.endswith(b"epoch2")
