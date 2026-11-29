"""Public invite preview endpoint for join deep links."""
from __future__ import annotations

import pytest
from httpx import AsyncClient

from tests.conftest import auth_hdr, register


async def _channel_with_invite(client: AsyncClient) -> tuple[dict, str, str]:
    """Owner + channel + raw invite code."""
    owner = await register(client, "previewowner")
    h = auth_hdr(owner)
    r = await client.post("/api/v1/channels", json={"name": "Preview Channel"}, headers=h)
    assert r.status_code == 201, r.text
    channel = r.json()
    r = await client.post(f"/api/v1/channels/{channel['id']}/invites", headers=h)
    assert r.status_code in (200, 201), r.text
    return owner, channel, r.json()["invite_code"]


@pytest.mark.asyncio
async def test_preview_valid_invite_no_auth(client: AsyncClient):
    _, channel, code = await _channel_with_invite(client)
    r = await client.get(f"/api/v1/invites/{code}/preview")
    assert r.status_code == 200, r.text
    body = r.json()
    assert body["valid"] is True
    assert body["channel_id"] == channel["id"]
    assert body["channel_name"] == "Preview Channel"


@pytest.mark.asyncio
async def test_preview_invalid(client: AsyncClient):
    await _channel_with_invite(client)
    r = await client.get("/api/v1/invites/WT-XXXX-XXXX/preview")
    assert r.status_code == 200 and r.json()["valid"] is False
    assert r.json()["reason"] == "invalid_or_expired"


@pytest.mark.asyncio
async def test_preview_rate_limited_per_ip(client: AsyncClient, monkeypatch):
    from app.core import ratelimit
    from app.api import channels as ch

    _, _, code = await _channel_with_invite(client)
    # tighten the per-IP limit for the test
    monkeypatch.setattr(ch, "check_rate_limit", ratelimit.check_rate_limit)
    # flood previews with distinct bogus codes until 429
    codes = [f"bogus{i}bogus{i}" for i in range(30)]
    saw_429 = False
    for c in codes:
        r = await client.get(f"/api/v1/invites/{c}/preview")
        if r.status_code == 429:
            saw_429 = True
            break
        assert r.status_code == 200 and r.json()["valid"] is False
    assert saw_429, "expected rate limiting to kick in for guess attempts"
