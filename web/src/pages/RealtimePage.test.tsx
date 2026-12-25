import { render, screen } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import RealtimePage from "./RealtimePage";
import { useAdminRealtime } from "../lib/queries";
import type { AdminRealtime } from "../lib/schemas";

vi.mock("../lib/queries", () => ({ useAdminRealtime: vi.fn() }));
const mocked = vi.mocked(useAdminRealtime);

const sample: AdminRealtime = {
  ws_connections: 3,
  ws_channels: 1,
  ws_channel_counts: [{ channel_id: "chan-1", channel_name: "گروه آزمایشی", connections: 3 }],
  ws_join_rate_limit: 10,
  ws_join_rate_window_seconds: 10,
  ws_floor_rate_limit: 10,
  ws_floor_rate_window_seconds: 10,
  floor_lease_seconds: 60,
  floor_queue_depth: 20,
  floor_leases: [
    {
      channel_id: "chan-1",
      channel_name: "گروه آزمایشی",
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

function queryResult(
  data: AdminRealtime | undefined,
  overrides: Partial<{ isPending: boolean; isError: boolean; isFetching: boolean; error: { message: string } | null }> = {},
) {
  return {
    data,
    isPending: false,
    isError: false,
    isFetching: false,
    error: null,
    refetch: vi.fn(),
    ...overrides,
  } as unknown as ReturnType<typeof useAdminRealtime>;
}

describe("RealtimePage", () => {
  beforeEach(() => {
    mocked.mockReset();
  });

  it("shows real WS counts, Phase 4 WS rate limits and Redis floor leases", () => {
    mocked.mockReturnValue(queryResult(sample));
    render(<RealtimePage />);

    expect(screen.getByRole("heading", { name: "زیرساخت لحظه‌ای" })).toBeInTheDocument();
    expect(screen.getByText("اتصال‌های WebSocket (این نمونه)")).toBeInTheDocument();
    expect(screen.getByText("در حال صحبت")).toBeInTheDocument();
    expect(screen.getAllByText("گروه آزمایشی").length).toBeGreaterThan(0);
    expect(screen.getByText("۱ دستگاه")).toBeInTheDocument();
    expect(screen.getByText("سقف فریم join در WS")).toBeInTheDocument();
    expect(screen.getByText("سقف floor.request در WS")).toBeInTheDocument();
    expect(screen.getByText(/حداکثر ۱۰ فریم در هر ۱۰ ثانیه برای هر دستگاه/)).toBeInTheDocument();
    expect(screen.getByText("device-a")).toBeInTheDocument();
  });

  it("never shows fake zeros when Redis or the Hub snapshot is unavailable", () => {
    mocked.mockReturnValue(
      queryResult({
        ...sample,
        ws_connections: null,
        ws_channels: null,
        ws_channel_counts: null,
        floor_leases: null,
        active_floor_count: null,
        redis_ok: false,
      }),
    );
    render(<RealtimePage />);

    expect(screen.getByText("وضعیت Redis در دسترس نیست")).toBeInTheDocument();
    expect(screen.getByText("شمارندهٔ کانال‌ها در دسترس نیست")).toBeInTheDocument();
    expect(screen.getAllByText("در دسترس نیست").length).toBeGreaterThanOrEqual(2);
    expect(screen.queryByText("۰")).not.toBeInTheDocument();
  });

  it("surfaces request errors with a retry action", () => {
    mocked.mockReturnValue(
      queryResult(undefined, { isError: true, error: { message: "خطای شبکه" } }),
    );
    render(<RealtimePage />);

    expect(screen.getByText("خطایی رخ داد")).toBeInTheDocument();
    expect(screen.getByText("خطای شبکه")).toBeInTheDocument();
    expect(screen.getByRole("button", { name: "تلاش دوباره" })).toBeInTheDocument();
  });
});
