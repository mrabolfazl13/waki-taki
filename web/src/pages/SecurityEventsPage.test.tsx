import { fireEvent, render, screen, within } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import SecurityEventsPage from "./SecurityEventsPage";
import { useSecurityEvents } from "../lib/queries";
import type { SecurityEvent } from "../lib/schemas";

vi.mock("../lib/queries", () => ({ useSecurityEvents: vi.fn() }));
const mocked = vi.mocked(useSecurityEvents);

const events: SecurityEvent[] = [
  {
    id: "1",
    type: "ws.join_rate_limited",
    severity: "warning",
    channel_id: "chan-1",
    user_id: "user-1",
    detail: { scope: "join" },
    created_at: "2026-12-25T19:00:00+00:00",
  },
  {
    id: "2",
    type: "ws.floor_rate_limited",
    severity: "warning",
    channel_id: "chan-1",
    user_id: "user-2",
    detail: {},
    created_at: "2026-12-25T19:01:00+00:00",
  },
  {
    id: "3",
    type: "media.epoch_mismatch",
    severity: "high",
    channel_id: "chan-2",
    user_id: null,
    detail: null,
    created_at: null,
  },
];

function queryResult(data: SecurityEvent[] | undefined, overrides: Record<string, unknown> = {}) {
  return {
    data,
    isPending: false,
    isError: false,
    isSuccess: data !== undefined,
    error: null,
    refetch: vi.fn(),
    ...overrides,
  } as unknown as ReturnType<typeof useSecurityEvents>;
}

describe("SecurityEventsPage", () => {
  beforeEach(() => {
    mocked.mockReset();
  });

  it("renders Persian labels for Phase 4 WS rate-limit events plus raw codes", () => {
    mocked.mockReturnValue(queryResult(events));
    render(<SecurityEventsPage />);
    const table = within(screen.getByRole("table"));

    expect(table.getByText("محدودیت نرخ فریم‌های join")).toBeInTheDocument();
    expect(table.getByText("محدودیت نرخ درخواست‌های کف صحبت")).toBeInTheDocument();
    expect(table.getByText("عدم تطابق دورهٔ فریم صوتی")).toBeInTheDocument();
    expect(table.getByText("ws.join_rate_limited")).toBeInTheDocument();
    expect(table.getByText("ws.floor_rate_limited")).toBeInTheDocument();
    expect(table.getAllByText("هشدار").length).toBeGreaterThanOrEqual(2);
    expect(table.getByText("بالا")).toBeInTheDocument();
  });

  it("filters by event type", () => {
    mocked.mockReturnValue(queryResult(events));
    render(<SecurityEventsPage />);

    fireEvent.change(screen.getByLabelText("نوع رویداد"), {
      target: { value: "ws.floor_rate_limited" },
    });
    const table = within(screen.getByRole("table"));

    expect(table.getByText("محدودیت نرخ درخواست‌های کف صحبت")).toBeInTheDocument();
    expect(table.queryByText("محدودیت نرخ فریم‌های join")).not.toBeInTheDocument();
    expect(screen.getByText(/۱ رویداد از ۳ رویداد دریافتی/)).toBeInTheDocument();
  });

  it("searches event labels and details", () => {
    mocked.mockReturnValue(queryResult(events));
    render(<SecurityEventsPage />);

    fireEvent.change(screen.getByLabelText("جست‌وجو"), { target: { value: "عدم تطابق" } });
    const table = within(screen.getByRole("table"));

    expect(table.getByText("عدم تطابق دورهٔ فریم صوتی")).toBeInTheDocument();
    expect(table.queryByText("محدودیت نرخ فریم‌های join")).not.toBeInTheDocument();
  });

  it("shows the empty state when the server reports no events", () => {
    mocked.mockReturnValue(queryResult([]));
    render(<SecurityEventsPage />);
    expect(screen.getByText("رویداد امنیتی ثبت نشده است")).toBeInTheDocument();
  });
});
