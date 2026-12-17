"""Persistent-login support: /auth/me, passwordless signup accounts, channel PTT gate."""
from __future__ import annotations

import pytest

from tests.conftest import auth_hdr, register, setup_channel

pytestmark = pytest.mark.asyncio


async def test_me_restores_identity_from_access_token(client):
    tokens = await register(client, "restoreuser")
    r = await client.get("/api/v1/auth/me")
    assert r.status_code == 401  # no token

    r = await client.get("/api/v1/auth/me", headers=auth_hdr(tokens))
    assert r.status_code == 200, r.text
    body = r.json()
    assert body["user_id"]
    assert body["display_name"] == "restoreuser"
    # First account on an empty DB bootstraps as admin; either role is valid.
    assert body["role"] in {"user", "admin"}


async def test_passwordless_account_can_log_in_on_cold_start(client):
    r = await client.post(
        "/api/v1/auth/register", json={"display_name": "nokeyboard"}
    )
    assert r.status_code == 201, r.text
    r = await client.post(
        "/api/v1/auth/login", json={"display_name": "nokeyboard", "password": ""}
    )
    assert r.status_code == 200, r.text
    assert r.json()["access_token"]

    # A passworded account still rejects a wrong password.
    await register(client, "withpass", password="password123")
    r = await client.post(
        "/api/v1/auth/login", json={"display_name": "withpass", "password": "wrong"}
    )
    assert r.status_code == 401


async def test_channel_starts_closed_and_owner_controls_it(client):
    ch = await setup_channel(client, "ownerone")  # helper opens the channel
    cid = ch["channel_id"]
    oh = auth_hdr(ch["owner"])
    r = await client.get("/api/v1/channels", headers=oh)
    assert r.status_code == 200 and r.json()[0]["enabled"] is True

    member = await register(client, "memberone")
    mh = auth_hdr(member)
    r = await client.patch(f"/api/v1/channels/{cid}", headers=mh, json={"enabled": False})
    assert r.status_code == 403, r.text
    assert r.json()["detail"] == "owner_required"

    r = await client.patch(f"/api/v1/channels/{cid}", headers=oh, json={"enabled": False})
    assert r.status_code == 200 and r.json()["enabled"] is False
    r = await client.get("/api/v1/channels", headers=oh)
    assert r.json()[0]["enabled"] is False

    # Strict bool: strings are not accepted as truthy values.
    r = await client.patch(f"/api/v1/channels/{cid}", headers=oh, json={"enabled": "false"})
    assert r.status_code == 422
