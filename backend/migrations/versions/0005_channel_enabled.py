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
    # Channels that already existed before this gate must stay open: the column
    # default is `false` only so NEW channels start gated (owner enables PTT).
    # Without this backfill every live channel would go silent after the deploy.
    op.execute("UPDATE channels SET enabled = true")


def downgrade() -> None:
    op.drop_column("channels", "enabled")
