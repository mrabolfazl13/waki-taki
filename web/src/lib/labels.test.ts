import { describe, expect, it } from "vitest";
import {
  CONFIG_GROUP_ORDER,
  FLOOR_STATE_META,
  SECURITY_EVENT_TYPES,
  SETTING_META,
  auditActionHint,
  auditActionLabel,
  boolFa,
  configFieldMeta,
  roleFa,
  securityEventHint,
  securityEventLabel,
  severityFa,
  statusFa,
} from "./labels";
import { adminRealtimeSchema, securityEventSchema } from "./schemas";

const PERSIAN = /[\u0600-\u06FF]/;

describe("Persian labels", () => {
  it("covers every backend security event type, including Phase 4 WS rate limits", () => {
    for (const type of SECURITY_EVENT_TYPES) {
      expect(securityEventLabel(type), type).not.toBe(type);
      expect(securityEventLabel(type), type).toMatch(PERSIAN);
      expect(securityEventHint(type), type).toMatch(PERSIAN);
    }
    expect(securityEventLabel("ws.join_rate_limited")).toBe("محدودیت نرخ فریم‌های join");
    expect(securityEventLabel("ws.floor_rate_limited")).toBe("محدودیت نرخ درخواست‌های کف صحبت");
    expect(securityEventLabel("media.epoch_mismatch")).toBe("عدم تطابق دورهٔ فریم صوتی");
  });

  it("translates severities, roles and statuses", () => {
    expect(severityFa("critical")).toBe("بحرانی");
    expect(severityFa("warning")).toBe("هشدار");
    expect(roleFa("admin")).toBe("مدیر سیستم");
    expect(roleFa("user")).toBe("کاربر");
    expect(statusFa(true)).toBe("غیرفعال");
    expect(statusFa(false)).toBe("فعال");
    expect(boolFa(true)).toBe("بله");
    expect(boolFa(false)).toBe("خیر");
  });

  it("labels all audit actions written by admin.py", () => {
    const actions = [
      "invite.created",
      "invite.revoked",
      "user.disable",
      "user.enable",
      "user.role",
      "settings.update",
    ];
    for (const action of actions) {
      expect(auditActionLabel(action), action).not.toBe(action);
      expect(auditActionHint(action), action).toMatch(PERSIAN);
    }
  });

  it("groups every admin config key and exposes the new WS limits", () => {
    const keys = [
      "auth_rate_limit",
      "auth_rate_window_seconds",
      "invite_join_rate_limit",
      "invite_create_rate_limit",
      "floor_lease_seconds",
      "floor_request_timeout_seconds",
      "floor_rate_limit",
      "floor_rate_window_seconds",
      "floor_queue_depth",
      "max_channel_members",
      "invite_ttl_hours",
      "invite_max_uses",
      "envelope_ttl_hours",
      "media_replay_window",
      "access_token_minutes",
      "refresh_token_days",
      "ws_join_rate_limit",
      "ws_join_rate_window_seconds",
      "ws_floor_rate_limit",
      "ws_floor_rate_window_seconds",
    ];
    for (const key of keys) {
      const meta = configFieldMeta(key);
      expect(meta.label, key).not.toBe(key);
      expect(meta.label, key).toMatch(PERSIAN);
      expect(CONFIG_GROUP_ORDER).toContain(meta.group);
    }
    expect(configFieldMeta("ws_join_rate_limit").group).toBe("limits");
    expect(configFieldMeta("ws_floor_rate_limit").group).toBe("limits");
    expect(configFieldMeta("unknown_key").group).toBe("other");
  });

  it("has Persian labels for all system settings and floor states", () => {
    for (const key of ["registration_enabled", "maintenance_mode", "invite_creation_enabled"]) {
      expect(SETTING_META[key]?.label).toMatch(PERSIAN);
      expect(SETTING_META[key]?.hint).toMatch(PERSIAN);
    }
    expect(FLOOR_STATE_META.speaking?.label).toBe("در حال صحبت");
    expect(FLOOR_STATE_META.expired?.label).toBe("منقضی‌شده");
  });
});

describe("Phase 4 schemas", () => {
  const realtime = {
    ws_connections: 3,
    ws_channels: 1,
    ws_channel_counts: [{ channel_id: "c1", channel_name: "گروه", connections: 3 }],
    ws_join_rate_limit: 10,
    ws_join_rate_window_seconds: 10,
    ws_floor_rate_limit: 10,
    ws_floor_rate_window_seconds: 10,
    floor_lease_seconds: 60,
    floor_queue_depth: 20,
    floor_leases: [
      {
        channel_id: "c1",
        channel_name: "گروه",
        channel_enabled: true,
        epoch: 2,
        state: "speaking",
        holder_device_id: "device-a",
        lease_expires_at: "2026-12-25T20:00:00+00:00",
        granted_at: "2026-12-25T19:59:00+00:00",
        remaining_ms: 42_000,
        queue_length: 1,
      },
    ],
    active_floor_count: 1,
    redis_ok: true,
    checked_at: "2026-12-25T20:00:00+00:00",
  };

  it("accepts a realtime snapshot and rejects fabricated states", () => {
    const parsed = adminRealtimeSchema.parse(realtime);
    expect(parsed.floor_leases?.[0]?.state).toBe("speaking");
    expect(() =>
      adminRealtimeSchema.parse({
        ...realtime,
        floor_leases: [{ ...realtime.floor_leases[0], state: "unknown" }],
      }),
    ).toThrow();
  });

  it("keeps security event ids tolerant of numeric SQL ids", () => {
    const parsed = securityEventSchema.parse({
      id: 7,
      type: "ws.join_rate_limited",
      severity: "warning",
      detail: {},
    });
    expect(parsed.id).toBe("7");
  });
});
