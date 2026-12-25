import { fireEvent, render, screen } from "@testing-library/react";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { QueryClient, QueryClientProvider } from "@tanstack/react-query";
import { beforeEach, describe, expect, it, vi } from "vitest";
import { AppLayout } from "./layout";

vi.mock("../lib/auth", () => ({
  useAuth: () => ({
    isAuthenticated: true,
    login: async () => {},
    logout: async () => {},
  }),
}));

function renderLayout() {
  const queryClient = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={queryClient}>
      <MemoryRouter
        initialEntries={["/"]}
        future={{ v7_startTransition: true, v7_relativeSplatPath: true }}
      >
        <Routes>
          <Route element={<AppLayout />}>
            <Route path="/" element={<div>محتوای آزمایشی</div>} />
          </Route>
        </Routes>
      </MemoryRouter>
    </QueryClientProvider>,
  );
}

describe("AppLayout", () => {
  beforeEach(() => {
    document.documentElement.classList.remove("dark");
  });

  it("renders Persian RTL navigation and the new realtime section", () => {
    renderLayout();
    expect(screen.getByRole("navigation", { name: "ناوبری اصلی" })).toBeInTheDocument();
    expect(screen.getByRole("link", { name: /داشبورد/ })).toHaveAttribute("href", "/");
    expect(screen.getByRole("link", { name: /زیرساخت لحظه‌ای/ })).toHaveAttribute("href", "/realtime");
    expect(screen.getByRole("link", { name: /رویدادهای امنیتی/ })).toBeInTheDocument();
  });

  it("persists the dark/light theme choice in localStorage", () => {
    renderLayout();
    const toggle = screen.getAllByRole("button", { name: "تغییر به حالت تاریک" })[0];
    expect(toggle).toBeDefined();
    fireEvent.click(toggle!);
    expect(screen.getAllByRole("button", { name: "تغییر به حالت روشن" }).length).toBeGreaterThan(0);
    expect(document.documentElement.classList.contains("dark")).toBe(true);
    expect(window.localStorage.getItem("securetalk.admin.theme")).toBe("dark");
  });

  it("opens and closes the mobile navigation with accessible state", () => {
    renderLayout();
    const menuButton = screen.getByRole("button", { name: "باز کردن منو" });
    expect(menuButton).toHaveAttribute("aria-expanded", "false");
    fireEvent.click(menuButton);
    expect(screen.getByRole("button", { name: "بستن منو" })).toHaveAttribute("aria-expanded", "true");
    expect(document.getElementById("mobile-navigation")).not.toBeNull();
    fireEvent.keyDown(window, { key: "Escape" });
    expect(document.getElementById("mobile-navigation")).toBeNull();
  });
});
