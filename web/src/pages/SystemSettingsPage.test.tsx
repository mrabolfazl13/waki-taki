import { fireEvent, render, screen, waitFor } from "@testing-library/react";
import { beforeEach, describe, expect, it, vi } from "vitest";
import SystemSettingsPage from "./SystemSettingsPage";

const { mutate } = vi.hoisted(() => ({ mutate: vi.fn() }));

vi.mock("../lib/queries", () => ({
  useAdminSettings: () => ({
    isPending: false,
    isError: false,
    error: null,
    data: {
      registration_enabled: true,
      maintenance_mode: false,
      invite_creation_enabled: true,
    },
    refetch: vi.fn(),
  }),
  useUpdateAdminSettings: () => ({
    isPending: false,
    isError: false,
    error: null,
    mutate,
  }),
}));

describe("SystemSettingsPage", () => {
  beforeEach(() => {
    mutate.mockReset();
    mutate.mockImplementation((_values: unknown, opts?: { onSuccess?: () => void }) => {
      opts?.onSuccess?.();
    });
  });

  it("shows Persian setting labels and saves only changed keys", async () => {
    render(<SystemSettingsPage />);

    expect(screen.getByRole("heading", { name: "تنظیمات سیستم" })).toBeInTheDocument();
    expect(screen.getByText("اجازهٔ ثبت‌نام حساب جدید")).toBeInTheDocument();
    const maintenance = screen.getByLabelText("حالت تعمیر و نگهداری");
    const save = screen.getByRole("button", { name: "ذخیرهٔ تغییرات" });
    expect(save).toBeDisabled();

    fireEvent.click(maintenance);
    expect(save).toBeEnabled();
    expect(screen.getByText("تغییرات ذخیره‌نشده دارید.")).toBeInTheDocument();
    fireEvent.click(save);

    await waitFor(() => {
      expect(mutate).toHaveBeenCalledWith({ maintenance_mode: true }, expect.any(Object));
    });
    expect(screen.getByText("تغییرات با موفقیت ذخیره شد ✓")).toBeInTheDocument();
  });
});
