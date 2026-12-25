"""Phase 2 backend perf tests: atomic replay dedupe and non-blocking slow receivers."""
from __future__ import annotations

import asyncio
import time

import fakeredis.aioredis
import pytest

from app.realtime.hub import MEDIA_HEADER, Conn, Hub

pytestmark = pytest.mark.asyncio


class RecordingWS:
    def __init__(self, delay: float = 0.0):
        self.delay = delay
        self.frames: list[bytes] = []
        self.texts: list[str] = []

    async def send_bytes(self, payload: bytes) -> None:
        if self.delay:
            await asyncio.sleep(self.delay)
        self.frames.append(payload)

    async def send_text(self, payload: str) -> None:
        self.texts.append(payload)


async def _make_hub_with_floor():
    redis = fakeredis.aioredis.FakeRedis(decode_responses=True)
    hub = Hub(redis, session_factory=None)
    odev = "a" * 32
    await redis.hset(
        "floor:ch-perf",
        mapping={"holder_device_id": odev, "expires_at_ms": str(int(time.time() * 1000) + 60_000)},
    )
    return redis, hub, odev


async def test_atomic_replay_only_one_of_concurrent_duplicate_frames_passes():
    redis, hub, odev = await _make_hub_with_floor()
    sender_ws = RecordingWS()
    recv_ws = RecordingWS()
    sender = Conn(ws=sender_ws, user_id="u1", role="user", device_id=odev, channel_id="ch-perf", epoch=1, enabled=True)
    receiver = Conn(ws=recv_ws, user_id="u2", role="user", device_id="b" * 32, channel_id="ch-perf", epoch=1, enabled=True)
    hub.conns[odev] = sender
    hub.conns[receiver.device_id] = receiver
    hub.register_conn(sender)
    hub.register_conn(receiver)
    # Avoid DB lookup for epoch (matches conn.epoch = 1).

    frame = MEDIA_HEADER.pack(1, bytes.fromhex(odev), 42) + b"voice-frame"
    await asyncio.gather(*(hub.handle_media(sender, frame) for _ in range(10)))
    await asyncio.sleep(0.1)

    assert len(recv_ws.frames) == 1, f"expected exactly 1 fanout, got {len(recv_ws.frames)}"
    replay_msgs = [t for t in sender_ws.texts if "replay_detected" in t]
    assert len(replay_msgs) == 9

    # Distinct sequence numbers must never be rejected as duplicates. Pace the
    # frames like real 50 fps media (20 ms) so the receiver's bounded 16-slot
    # outbox can drain; a tight loop legitimately DROP_OLDEST's on a slow CI VM.
    for seq in range(1, 31):
        await hub.handle_media(sender, MEDIA_HEADER.pack(1, bytes.fromhex(odev), seq) + b"f")
        await asyncio.sleep(0.02)
    await asyncio.sleep(0.1)
    assert len(recv_ws.frames) == 31
    await redis.aclose()


async def test_slow_receiver_never_blocks_fast_receiver():
    redis = fakeredis.aioredis.FakeRedis(decode_responses=True)
    hub = Hub(redis, session_factory=None)
    slow_ws = RecordingWS(delay=0.5)
    fast_ws = RecordingWS(delay=0.0)
    slow = Conn(ws=slow_ws, user_id="slow", role="user", device_id="s", channel_id="ch-perf")
    fast = Conn(ws=fast_ws, user_id="fast", role="user", device_id="f", channel_id="ch-perf")
    hub.register_conn(slow)
    hub.register_conn(fast)
    try:
        fanout_total_s = 0.0
        for i in range(25):
            t_a = time.monotonic()
            await hub._fanout_media("ch-perf", b"frame-%d" % i, exclude_device=None)
            fanout_total_s += time.monotonic() - t_a
            # Simulate real 20 ms (50 fps) media pacing between packets.
            await asyncio.sleep(0.02)
        await asyncio.sleep(0.05)

        assert fanout_total_s < 0.05, f"fanout blocked for {fanout_total_s:.3f}s"
        assert len(fast_ws.frames) == 25, f"fast receiver missed frames: {len(fast_ws.frames)}"
        # Slow receiver's queue never exceeds its 16-frame cap.
        assert slow.outbox is not None and slow.outbox.qsize() <= 16
        assert slow.dropped_frames > 0
    finally:
        hub._unregister_conn(slow)
        hub._unregister_conn(fast)
        await redis.aclose()
