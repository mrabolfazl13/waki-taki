"""T4-4: floor lease expiry frees the channel for the next speaker."""
from __future__ import annotations

import time

import fakeredis.aioredis
import pytest

from app.floor_control import service as floor


@pytest.mark.asyncio
async def test_expired_floor_lease_reports_idle_and_allows_next_speaker():
    redis = fakeredis.aioredis.FakeRedis(decode_responses=True)
    channel = "ch-lease-expiry"

    first = await floor.request_floor(redis, channel, "device-a")
    assert first.granted and first.holder_device_id == "device-a"
    assert (await floor.floor_state(redis, channel))["holder_device_id"] == "device-a"

    # Age the stored lease past its expiry without an explicit release.
    expired = int(time.time() * 1000) - 1_000
    await redis.hset(floor.floor_key(channel), "expires_at_ms", str(expired))

    state = await floor.floor_state(redis, channel)
    assert state == {"state": "idle", "holder_device_id": None}

    # The next device is granted immediately instead of being queued behind a ghost.
    second = await floor.request_floor(redis, channel, "device-b")
    assert second.granted and second.holder_device_id == "device-b"
    assert (await floor.floor_state(redis, channel))["holder_device_id"] == "device-b"
    await redis.aclose()


@pytest.mark.asyncio
async def test_expired_lease_does_not_keep_old_holder_floor():
    redis = fakeredis.aioredis.FakeRedis(decode_responses=True)
    channel = "ch-lease-takeover"

    first = await floor.request_floor(redis, channel, "device-a")
    assert first.granted
    await redis.hset(floor.floor_key(channel), "expires_at_ms", str(int(time.time() * 1000) - 1_000))

    # The old holder's re-request is a fresh grant at a new lease, not an eternal hold.
    renewed = await floor.request_floor(redis, channel, "device-a")
    assert renewed.granted and renewed.lease_expires_ms is not None
    assert renewed.lease_expires_ms > int(time.time() * 1000)

    # A second device is queued behind the renewed lease, then promoted on expiry.
    queued = await floor.request_floor(redis, channel, "device-b")
    assert not queued.granted and queued.reason == "busy" and queued.queue_position == 1
    await redis.hset(floor.floor_key(channel), "expires_at_ms", str(int(time.time() * 1000) - 1_000))
    takeover = await floor.request_floor(redis, channel, "device-b")
    assert takeover.granted and takeover.holder_device_id == "device-b"
    await redis.aclose()
