import { useEffect, useState } from "react";
import { NavLink, Navigate, Outlet, useLocation, useNavigate } from "react-router-dom";
import { useQueryClient } from "@tanstack/react-query";
import { useAuth } from "../lib/auth";
import { BrandMark } from "./brand-mark";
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
      variant="outline"
      size="sm"
      className="gap-1.5 px-3"
      aria-label={dark ? "تغییر به حالت روشن" : "تغییر به حالت تاریک"}
      title={dark ? "حالت روشن" : "حالت تاریک"}
      aria-pressed={dark}
      onClick={() => setDark((d) => !d)}
    >
      <span aria-hidden="true">{dark ? "☀" : "☾"}</span>
      <span className="hidden sm:inline">{dark ? "روشن" : "تاریک"}</span>
    </Button>
  );
}

export function RequireAuth() {
  const { isAuthenticated } = useAuth();
  if (!isAuthenticated) return <Navigate to="/login" replace />;
  return <AppLayout />;
}

export function Brand({ compact }: { compact?: boolean }) {
  return (
    <div className="flex items-center gap-3">
      <BrandMark size={compact ? "sm" : "md"} />
      {!compact && (
        <span className="leading-tight">
          <span className="block text-base font-extrabold tracking-tight">واکیتاکی</span>
          <span className="block text-[11px] font-medium text-muted-foreground">کنسول مدیریت</span>
        </span>
      )}
    </div>
  );
}

export function AppLayout() {
  const { logout } = useAuth();
  const navigate = useNavigate();
  const queryClient = useQueryClient();
  const location = useLocation();
  const [mobileOpen, setMobileOpen] = useState(false);

  useEffect(() => {
    if (!mobileOpen) return;
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape") setMobileOpen(false);
    };
    window.addEventListener("keydown", onKeyDown);
    return () => window.removeEventListener("keydown", onKeyDown);
  }, [mobileOpen]);

  const current =
    navGroups.flatMap((group) => group.items).find((item) =>
      item.to === "/" ? location.pathname === "/" : location.pathname.startsWith(item.to),
    ) ?? null;

  const handleLogout = async () => {
    await logout();
    queryClient.clear();
    navigate("/login", { replace: true });
  };

  const sidebar = (
    <div className="flex h-full flex-col">
      <div className="px-5 pb-4 pt-5">
        <Brand />
      </div>
      <nav className="flex-1 space-y-6 overflow-y-auto px-3 py-2" aria-label="ناوبری اصلی">
        {navGroups.map((group) => (
          <div key={group.title}>
            <p className="px-3 pb-2 text-[10px] font-bold tracking-wider text-muted-foreground/65">
              {group.title}
            </p>
            <ul className="space-y-1">
              {group.items.map((item) => (
                <li key={item.to}>
                  <NavLink
                    to={item.to}
                    end={item.to === "/"}
                    onClick={() => setMobileOpen(false)}
                    className={({ isActive }) =>
                      `group relative flex items-center gap-3 rounded-xl px-3 py-2.5 text-[13px] font-medium transition-all duration-200 ${
                        isActive
                          ? "bg-gradient-to-l from-primary/15 via-primary/[0.07] to-transparent text-primary shadow-sm ring-1 ring-inset ring-primary/15"
                          : "text-muted-foreground hover:bg-muted/70 hover:text-foreground"
                      }`
                    }
                  >
                    {({ isActive }) => (
                      <>
                        {isActive && (
                          <span
                            className="absolute end-0 top-1/2 h-5 w-1 -translate-y-1/2 rounded-s-full bg-gradient-to-b from-primary to-[var(--color-brand-2)]"
                            aria-hidden="true"
                          />
                        )}
                        <span
                          className={`grid size-7 place-items-center rounded-lg text-[11px] transition-colors ${
                            isActive
                              ? "bg-primary text-primary-foreground shadow-sm"
                              : "bg-muted/80 text-muted-foreground group-hover:text-foreground"
                          }`}
                          aria-hidden="true"
                        >
                          {item.icon}
                        </span>
                        <span className="min-w-0 truncate">{item.label}</span>
                      </>
                    )}
                  </NavLink>
                </li>
              ))}
            </ul>
          </div>
        ))}
      </nav>
      <div className="space-y-2 border-t border-border/60 p-3">
        <div className="flex items-center justify-between rounded-xl bg-muted/40 px-3 py-2 text-[11px] text-muted-foreground">
          <span>نسخهٔ پنل</span>
          <span className="font-semibold tabular-nums" dir="ltr">۰.۱۷.۰</span>
        </div>
        <Button variant="outline" size="sm" className="w-full" onClick={handleLogout}>
          خروج از حساب
        </Button>
      </div>
    </div>
  );

  return (
    <div className="relative min-h-screen">
      <a
        href="#main-content"
        className="sr-only focus:not-sr-only focus:absolute focus:z-50 focus:rounded-lg focus:bg-card focus:p-2"
      >
        رفتن به محتوا
      </a>

      {/* mobile top bar */}
      <header className="sticky top-0 z-40 flex items-center justify-between border-b border-border/60 bg-card/80 px-4 py-2.5 backdrop-blur-xl lg:hidden">
        <div className="flex items-center gap-2">
          <Button
            variant="ghost"
            size="icon"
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
            className="fixed inset-0 top-[57px] z-30 cursor-default bg-slate-950/45 backdrop-blur-sm lg:hidden"
            onClick={() => setMobileOpen(false)}
          />
          <aside
            id="mobile-navigation"
            className="fixed inset-x-0 top-[57px] z-40 max-h-[calc(100vh-57px)] overflow-y-auto border-b border-border/60 bg-card/95 shadow-2xl backdrop-blur-xl lg:hidden"
          >
            {sidebar}
          </aside>
        </>
      )}

      {/* desktop sidebar */}
      <aside className="fixed inset-y-0 start-0 z-30 hidden w-64 border-e border-border/60 bg-card/75 backdrop-blur-xl lg:block">
        {sidebar}
      </aside>

      <div className="lg:ps-64">
        <header className="sticky top-0 z-20 hidden items-center justify-between border-b border-border/50 bg-background/70 px-8 py-3.5 backdrop-blur-xl lg:flex">
          <div className="flex items-center gap-2 text-sm">
            <span className="text-muted-foreground">پنل مدیریت</span>
            <span className="text-muted-foreground/40">/</span>
            <span className="font-semibold">{current?.label ?? "واکیتاکی"}</span>
          </div>
          <div className="flex items-center gap-3">
            <span className="inline-flex items-center gap-2 rounded-full border border-success/20 bg-success/10 px-3 py-1 text-[11px] font-semibold text-success">
              <span className="size-1.5 rounded-full bg-success" aria-hidden="true" />
              رمزنگاری سرتاسری
            </span>
            <ThemeToggle />
          </div>
        </header>
        <main id="main-content" className="mx-auto w-full max-w-7xl p-4 sm:p-6 lg:p-8">
          <Outlet />
        </main>
      </div>
    </div>
  );
}
