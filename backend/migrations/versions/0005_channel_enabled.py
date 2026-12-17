"""channel enabled flag (owner-controlled PTT gate)

Revision ID: 0005_channel_enabled
Revises: 0004_multiuse_invites
Create Date: 2026-12-06
"""
from __future__ import annotations

import sqlalchemy as sa
from alembic import op

revision = "0005_channel_enabled"
down_revision = "0004_multiuse_invites"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column(
        "channels",
        sa.Column("enabled", sa.Boolean(), nullable=False, server_default=sa.false()),
    )


def downgrade() -> None:
    op.drop_column("channels", "enabled")
