"""Security log anti-flooding: _record_security must not write 1 DB row per media frame."""
from __future__ import annotations

import asyncio

import fakeredis.aioredis
import pytest

from app.realtime.hub import Hub


class _FakeSession:
    def __init__(self, counter: dict):
        self.counter = counter

    async def __aenter__(self):
        return self

    async def __aexit__(self, *exc):
        return False

    def add(self, obj) -> None:
        self.counter["added"] += 1

    async def commit(self) -> None:
        self.counter["commits"] += 1


class _FailingRedis:
    async def set(self, *args, **kwargs):
        raise RuntimeError("redis down")


@pytest.mark.asyncio
async def test_security_log_throttled_to_one_row_per_10s():
    counter = {"added": 0, "commits": 0}
    redis = fakeredis.aioredis.FakeRedis(decode_responses=True)
    hub = Hub(redis, lambda: _FakeSession(counter))

    # Simulate 50 concurrent replayed frames from the same user.
    await asyncio.gather(*[hub._record_security("ch-1", "user-1", "media.replay") for _ in range(50)])

    assert counter["commits"] == 1, f"expected 1 DB commit, got {counter['commits']}"

    # A different event type or user still gets its own row.
    await hub._record_security("ch-1", "user-1", "media.epoch_mismatch")
    await hub._record_security("ch-1", "user-2", "media.replay")
    assert counter["commits"] == 3

    # Keys expire after 10 seconds: TTL must be set on Redis keys.
    ttl = await redis.ttl("ratelimit:seclog:media.replay:user-1")
    assert 0 < ttl <= 10
    await redis.aclose()


@pytest.mark.asyncio
async def test_security_log_still_records_if_redis_throttle_fails():
    counter = {"added": 0, "commits": 0}
    hub = Hub(_FailingRedis(), lambda: _FakeSession(counter))
    await hub._record_security("ch-1", "user-1", "media.replay")
    assert counter["commits"] == 1
