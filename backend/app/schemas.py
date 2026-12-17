"""Pydantic request/response schemas."""
from __future__ import annotations

from typing import Literal

import pydantic
from pydantic import BaseModel, Field, StrictBool, field_validator, model_validator


class RegisterIn(BaseModel):
    display_name: str = Field(min_length=1, max_length=64)
    password: str | None = Field(default=None, min_length=8, max_length=128)
    invite_code: str | None = Field(default=None, min_length=4, max_length=64)

    @field_validator("invite_code")
    @classmethod
    def strip_code(cls, v: str | None) -> str | None:
        if v is not None:
            v = v.strip().upper() or None
        return v

    @field_validator("display_name")
    @classmethod
    def strip(cls, v: str) -> str:
        v = v.strip()
        if not v:
            raise ValueError("display_name must not be blank")
        return v


class SignupInviteCreateIn(BaseModel):
    ttl_hours: int = Field(default=72, ge=1, le=24 * 30)
    max_uses: int = Field(default=1, ge=1, le=500)


class SignupInviteOut(BaseModel):
    id: str
    created_by: str
    created_at: str
    expires_at: str
    used_by: str | None = None
    used_at: str | None = None
    used_count: int = 0
    max_uses: int = 1
    # Only present in the create response, so the raw code is shown once.
    code: str | None = None


class LoginIn(BaseModel):
    display_name: str
    # Accounts created without a password log in with the display name alone;
    # the signup invite is the registration gate and the session stays signed in.
    password: str = ""


class TokenPair(BaseModel):
    access_token: str
    refresh_token: str
    token_type: str = "bearer"


class MeOut(BaseModel):
    """Identity used by clients to restore a persisted session on cold start."""

    user_id: str
    display_name: str
    role: str


class RefreshIn(BaseModel):
    refresh_token: str


class PrekeyIn(BaseModel):
    """Accepts Android {key_id, pubkey} objects and web/legacy raw strings."""
    model_config = pydantic.ConfigDict(populate_by_name=True)

    id: int | None = Field(default=None, alias="key_id", validation_alias=pydantic.AliasChoices("key_id", "id"))
    public: str | None = Field(default=None, alias="pubkey", validation_alias=pydantic.AliasChoices("pubkey", "public"))


class DeviceIn(BaseModel):
    identity_pubkey: str = Field(min_length=16, max_length=512)
    signing_pubkey: str = Field(min_length=16, max_length=512)
    signed_prekey: str = Field(min_length=16, max_length=512)
    name: str | None = Field(default=None, max_length=64)
    one_time_prekeys: list[str | PrekeyIn] = Field(default_factory=list, max_length=100)

    @model_validator(mode="after")
    def normalize_prekeys(self):
        self.one_time_prekeys = [
            (k.public or "") if isinstance(k, PrekeyIn) else k for k in self.one_time_prekeys
        ]
        return self


class DeviceOut(BaseModel):
    """Extended shape matching the Android DeviceResponse contract."""
    device_id: str
    user_id: str
    name: str | None = None
    identity_pubkey: str = ""
    signing_pubkey: str = ""
    signed_prekey: str = ""
    prekey_signature: str = ""
    registered_at: int | None = None


class ChannelIn(BaseModel):
    name: str = Field(min_length=1, max_length=64)

    @field_validator("name")
    @classmethod
    def strip(cls, v: str) -> str:
        v = v.strip()
        if not v:
            raise ValueError("name must not be blank")
        return v


class ChannelOut(BaseModel):
    """Matches the Android ChannelResponse contract (owner_id required)."""
    id: str
    name: str
    owner_id: str = ""
    epoch: int
    member_count: int = 0
    is_owner: bool = False
    created_at: int = 0
    enabled: bool = False


class ChannelEnabledIn(BaseModel):
    """Owner-controlled PTT gate. Strict bool avoids truthy strings like 'false'."""

    enabled: StrictBool


class JoinIn(BaseModel):
    invite_code: str = Field(min_length=8, max_length=128)


class InviteOut(BaseModel):
    invite_code: str
    qr_payload: str


class InviteValidateIn(BaseModel):
    invite_code: str = Field(min_length=8, max_length=128)


class InviteValidateOut(BaseModel):
    valid: bool
    channel_id: str | None = None
    channel_name: str | None = None
    reason: str | None = None


class KeyDistributeIn(BaseModel):
    sender_device_id: str = Field(min_length=8, max_length=64)
    epoch: int = Field(ge=1)
    envelopes: list[dict] = Field(min_length=1, max_length=40)

    @field_validator("envelopes")
    @classmethod
    def check_envelopes(cls, v: list[dict]) -> list[dict]:
        for e in v:
            if "recipient_device_id" not in e or "envelope_ciphertext" not in e:
                raise ValueError("each envelope needs recipient_device_id and envelope_ciphertext")
        return v


class EnvelopeAckIn(BaseModel):
    envelope_ids: list[int] = Field(min_length=1, max_length=500)


class RotateIn(BaseModel):
    epoch: int | None = Field(default=None, ge=1)


class AdminSettingsIn(BaseModel):
    """Allow-listed operational toggles. Unknown keys are rejected (422)."""

    model_config = {"extra": "forbid"}

    registration_enabled: StrictBool | None = None
    maintenance_mode: StrictBool | None = None
    invite_creation_enabled: StrictBool | None = None

    @model_validator(mode="after")
    def require_at_least_one(self) -> AdminSettingsIn:
        if all(v is None for v in (self.registration_enabled, self.maintenance_mode, self.invite_creation_enabled)):
            raise ValueError("at least one setting must be provided")
        return self


class AdminSettingsOut(BaseModel):
    """Full effective settings (defaults merged with persisted overrides)."""

    registration_enabled: bool
    maintenance_mode: bool
    invite_creation_enabled: bool


class AdminRoleIn(BaseModel):
    user_id: str
    role: Literal["user", "admin"]


class UserOut(BaseModel):
    id: str
    display_name: str
    role: str
    disabled: bool
