import { useEffect, useState } from "react";
import { NavLink, Navigate, Outlet, useNavigate } from "react-router-dom";
import { useQueryClient } from "@tanstack/react-query";
import { useAuth } from "../lib/auth";
import { Button } from "./ui/button";

type NavItem = { to: string; label: string; icon: string };
type NavGroup = { title: string; items: NavItem[] };

const navGroups: NavGroup[] = [
  {
    title: "مدیریت",
    items: [
      { to: "/", label: "داشبورد", icon: "◧" },
      { to: "/users", label: "کاربران", icon: "◉" },
      { to: "/devices", label: "دستگاه‌ها", icon: "▤" },
      { to: "/channels", label: "کانال‌ها", icon: "◈" },
      { to: "/memberships", label: "عضویت‌ها", icon: "⧉" },
    ],
  },
  {
    title: "امنیت و دعوت",
    items: [
      { to: "/invites", label: "دعوت‌نامه‌های ثبت‌نام", icon: "✉" },
      { to: "/security-events", label: "رویدادهای امنیتی", icon: "⚠" },
      { to: "/audit-logs", label: "گزارش حسابرسی", icon: "☰" },
      { to: "/admin-roles", label: "نقش‌های مدیر", icon: "★" },
      { to: "/access-control", label: "کنترل دسترسی", icon: "⛨" },
    ],
  },
  {
    title: "سیستم",
    items: [
      { to: "/server-health", label: "سلامت سرور", icon: "♥" },
      { to: "/realtime", label: "زیرساخت لحظه‌ای", icon: "⇄" },
      { to: "/network-diagnostics", label: "عیب‌یابی شبکه", icon: "⌁" },
      { to: "/configuration", label: "پیکربندی", icon: "⚙" },
      { to: "/system-settings", label: "تنظیمات سیستم", icon: "☰" },
    ],
  },
];

const THEME_KEY = "securetalk.admin.theme";

function readInitialDark(): boolean {
  try {
    const stored = window.localStorage.getItem(THEME_KEY);
    if (stored === "dark") return true;
    if (stored === "light") return false;
  } catch {
    /* storage may be unavailable in private mode */
  }
  return window.matchMedia?.("(prefers-color-scheme: dark)")?.matches ?? true;
}

export function ThemeToggle() {
  const [dark, setDark] = useState<boolean>(readInitialDark);

  useEffect(() => {
    document.documentElement.classList.toggle("dark", dark);
    try {
      window.localStorage.setItem(THEME_KEY, dark ? "dark" : "light");
    } catch {
      /* ignore quota/private-mode errors */
    }
  }, [dark]);

  return (
    <Button
      variant="ghost"
      size="sm"
      aria-label={dark ? "تغییر به حالت روشن" : "تغییر به حالت تاریک"}
      title={dark ? "حالت روشن" : "حالت تاریک"}
      aria-pressed={dark}
      onClick={() => setDark((d) => !d)}
    >
      {dark ? "☀ روشن" : "☾ تاریک"}
    </Button>
  );
}

export function RequireAuth() {
  const { isAuthenticated } = useAuth();
  if (!isAuthenticated) return <Navigate to="/login" replace />;
  return <AppLayout />;
}

function Brand({ compact }: { compact?: boolean }) {
  return (
    <div className="flex items-center gap-3">
      <span
        className="grid size-9 shrink-0 place-items-center rounded-xl bg-primary font-extrabold text-primary-foreground shadow-sm"
        aria-hidden="true"
      >
        و
      </span>
      {!compact && (
        <span className="leading-tight">
          <span className="block text-sm font-bold">واکیتاکی</span>
          <span className="block text-[11px] text-muted-foreground">کنسول مدیریت</span>
        </span>
      )}
    </div>
  );
}

export function AppLayout() {
  const { logout } = useAuth();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const [mobileOpen, setMobileOpen] = useState(false);

  useEffect(() => {
    if (!mobileOpen) return;
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape") setMobileOpen(false);
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [mobileOpen]);

  const handleLogout = async () => {
    await logout();
    queryClient.clear();
    navigate("/login", { replace: true });
  };

  const sidebar = (
    <div className="flex h-full flex-col">
      <div className="border-b border-border px-5 py-4">
        <Brand />
      </div>
      <nav className="flex-1 space-y-5 overflow-y-auto px-3 py-4" aria-label="ناوبری اصلی">
        {navGroups.map((group) => (
          <div key={group.title}>
            <p className="px-3 pb-1.5 text-[11px] font-semibold tracking-wide text-muted-foreground/70">
              {group.title}
            </p>
            <ul className="space-y-0.5">
              {group.items.map((item) => (
                <li key={item.to}>
                  <NavLink
                    to={item.to}
                    end={item.to === "/"}
                    onClick={() => setMobileOpen(false)}
                    className={({ isActive }) =>
                      `flex items-center gap-2.5 rounded-lg px-3 py-2 text-sm transition-colors ${
                        isActive
                          ? "bg-primary/10 font-semibold text-primary"
                          : "text-muted-foreground hover:bg-muted hover:text-foreground"
                      }`
                    }
                  >
                    <span className="grid w-4 place-items-center text-xs opacity-70" aria-hidden="true">
                      {item.icon}
                    </span>
                    {item.label}
                  </NavLink>
                </li>
              ))}
            </ul>
          </div>
        ))}
      </nav>
      <div className="border-t border-border p-3">
        <Button variant="outline" size="sm" className="w-full" onClick={handleLogout}>
          خروج از حساب
        </Button>
      </div>
    </div>
  );

  return (
    <div className="min-h-screen">
      <a
        href="#main-content"
        className="sr-only focus:not-sr-only focus:absolute focus:z-50 focus:bg-card focus:p-2"
      >
        رفتن به محتوا
      </a>

      {/* mobile top bar */}
      <header className="sticky top-0 z-40 flex items-center justify-between border-b border-border bg-card px-4 py-2 lg:hidden">
        <div className="flex items-center gap-2">
          <Button
            variant="ghost"
            size="sm"
            onClick={() => setMobileOpen((o) => !o)}
            aria-label={mobileOpen ? "بستن منو" : "باز کردن منو"}
            aria-expanded={mobileOpen}
            aria-controls="mobile-navigation"
          >
            ☰
          </Button>
          <Brand compact />
        </div>
        <div className="flex items-center gap-2">
          <ThemeToggle />
          <Button variant="ghost" size="sm" onClick={handleLogout}>
            خروج
          </Button>
        </div>
      </header>
      {mobileOpen && (
        <>
          <button
            type="button"
            aria-label="بستن منوی کناری"
            className="fixed inset-0 top-[49px] z-30 cursor-default bg-black/30 lg:hidden"
            onClick={() => setMobileOpen(false)}
          />
          <aside
            id="mobile-navigation"
            className="fixed inset-x-0 top-[49px] z-40 max-h-[calc(100vh-49px)] overflow-y-auto border-b border-border bg-card shadow-lg lg:hidden"
          >
            {sidebar}
          </aside>
        </>
      )}

      {/* desktop sidebar */}
      <aside className="fixed inset-y-0 start-0 z-30 hidden w-64 border-e border-border bg-card lg:block">
        {sidebar}
      </aside>

      <div className="lg:ps-64">
        <header className="hidden items-center justify-between border-b border-border bg-card/80 px-6 py-3 backdrop-blur lg:flex">
          <p className="text-sm text-muted-foreground">پنل مدیریت واکیتاکی — رمزنگاری سرتاسری فعال</p>
          <ThemeToggle />
        </header>
        <main id="main-content" className="mx-auto w-full max-w-6xl p-4 lg:p-8">
          <Outlet />
        </main>
      </div>
    </div>
  );
}
