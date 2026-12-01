"""multi-use signup invite codes

Revision ID: 0004_multiuse_invites
Revises: 0003_signup_invites
Create Date: 2026-12-01
"""
from __future__ import annotations

import sqlalchemy as sa
from alembic import op

revision = "0004_multiuse_invites"
down_revision = "0003_signup_invites"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.add_column("signup_invites", sa.Column("used_count", sa.Integer(), nullable=False, server_default="0"))
    op.add_column("signup_invites", sa.Column("max_uses", sa.Integer(), nullable=False, server_default="1"))
    op.create_table(
        "signup_invite_uses",
        sa.Column("id", sa.String(32), primary_key=True),
        sa.Column("invite_id", sa.String(32), sa.ForeignKey("signup_invites.id"), nullable=False),
        sa.Column("user_id", sa.String(32), sa.ForeignKey("users.id"), nullable=False),
        sa.Column("used_at", sa.DateTime(timezone=True), nullable=False),
        sa.UniqueConstraint("invite_id", "user_id", name="uq_invite_user"),
    )


def downgrade() -> None:
    op.drop_table("signup_invite_uses")
    op.drop_column("signup_invites", "max_uses")
    op.drop_column("signup_invites", "used_count")
