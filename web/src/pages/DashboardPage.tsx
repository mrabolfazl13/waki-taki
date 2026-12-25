import type { ReactNode } from "react";
import { Link } from "react-router-dom";
import { Bar, BarChart, CartesianGrid, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import { useAdminRealtime, useChannels, useSecurityEvents, useUsers } from "../lib/queries";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "../components/ui/card";
import { LoadingState, UnavailableState } from "../components/ui/states";
import { SeverityBadge } from "../components/ui/badge";
import { securityEventLabel, severityFa } from "../lib/labels";
import { formatDateTime, formatNumber } from "../lib/utils";

function StatCard({
  title,
  value,
  hint,
  loading,
  unavailable,
  href,
  icon,
  tone,
}: {
  title: string;
  value: number | null;
  hint?: string;
  loading: boolean;
  unavailable: boolean;
  href: string;
  icon: ReactNode;
  tone: "primary" | "teal" | "amber" | "rose";
}) {
  const tones: Record<typeof tone, string> = {
    primary: "from-primary/15 to-primary/0 text-primary",
    teal: "from-[var(--color-brand-2)]/15 to-transparent text-[var(--color-brand-2)]",
    amber: "from-warning/15 to-transparent text-warning",
    rose: "from-destructive/15 to-transparent text-destructive",
  };
  const iconTones: Record<typeof tone, string> = {
    primary: "bg-primary/10 text-primary ring-primary/15",
    teal: "bg-[var(--color-brand-2)]/10 text-[var(--color-brand-2)] ring-[var(--color-brand-2)]/15",
    amber: "bg-warning/10 text-warning ring-warning/15",
    rose: "bg-destructive/10 text-destructive ring-destructive/15",
  };
  return (
    <Card className="group relative overflow-hidden transition-all duration-300 hover:-translate-y-0.5 hover:shadow-[0_22px_50px_-26px_rgba(15,118,110,0.45)]">
      <div className={`pointer-events-none absolute inset-0 bg-gradient-to-bl ${tones[tone]} opacity-80`} aria-hidden="true" />
      <CardHeader className="relative flex-row items-center justify-between space-y-0 pb-2">
        <CardDescription className="text-[12px] font-semibold text-muted-foreground">
          <Link to={href} className="transition-colors hover:text-foreground">
            {title}
          </Link>
        </CardDescription>
        <span className={`grid size-9 place-items-center rounded-xl ring-1 ring-inset ${iconTones[tone]}`} aria-hidden="true">
          {icon}
        </span>
      </CardHeader>
      <CardContent className="relative">
        {loading ? (
          <div className="h-10 w-20 animate-pulse rounded-lg bg-muted" aria-hidden="true" />
        ) : unavailable ? (
          <span className="text-sm text-warning">در دسترس نیست</span>
        ) : (
          <div className="flex items-baseline gap-2">
            <span className="text-3xl font-extrabold tracking-tight tabular-nums">
              {value === null ? "—" : formatNumber(value)}
            </span>
            {hint && <span className="text-xs text-muted-foreground">{hint}</span>}
          </div>
        )}
      </CardContent>
    </Card>
  );
}

const SEVERITY_ORDER = ["critical", "high", "medium", "low", "info"] as const;

function Icon({ path }: { path: string }) {
  return (
    <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round">
      <path d={path} />
    </svg>
  );
}

export default function DashboardPage() {
  const users = useUsers();
  const channels = useChannels();
  const events = useSecurityEvents();
  const realtime = useAdminRealtime();

  const anyLoading = users.isPending || channels.isPending || events.isPending || realtime.isPending;

  if (anyLoading) return <LoadingState label="در حال بارگذاری داشبورد…" />;

  const usersUnavailable = users.isError;
  const channelsUnavailable = channels.isError;
  const eventsUnavailable = events.isError;
  const realtimeUnavailable = realtime.isError;

  const disabledUsers = users.data?.filter((u) => u.disabled).length ?? null;
  const adminUsers = users.data?.filter((u) => u.role === "admin").length ?? null;

  const severityCounts = new Map<string, number>();
  for (const e of events.data ?? []) {
    const s = e.severity.toLowerCase();
    severityCounts.set(s, (severityCounts.get(s) ?? 0) + 1);
  }
  const chartData = SEVERITY_ORDER.map((sev) => ({
    severity: severityFa(sev),
    count: severityCounts.get(sev) ?? 0,
  }));
  const hasChartData = events.data != null;

  const wsConnections = realtime.data?.ws_connections ?? null;
  const activeFloors = realtime.data?.active_floor_count ?? null;

  const todayFa = new Date().toLocaleDateString("fa-IR", {
    weekday: "long",
    day: "numeric",
    month: "long",
    year: "numeric",
  });

  return (
    <div className="space-y-6">
      {/* Hero */}
      <section className="rise-in relative overflow-hidden rounded-[1.75rem] border border-primary/15 bg-gradient-to-bl from-[#07211c] via-[#0b2d27] to-[#0b1728] p-6 text-emerald-50 shadow-[0_26px_70px_-38px_rgba(4,47,38,0.8)] sm:p-8">
        <div className="grid-texture absolute inset-0 opacity-20" aria-hidden="true" />
        <div className="pointer-events-none absolute -end-24 -top-24 size-80 rounded-full bg-emerald-400/20 blur-3xl" aria-hidden="true" />
        <div className="pointer-events-none absolute -bottom-28 start-1/4 size-72 rounded-full bg-cyan-400/15 blur-3xl" aria-hidden="true" />
        <div className="relative flex flex-wrap items-end justify-between gap-6">
          <div className="max-w-xl space-y-3">
            <span className="inline-flex items-center gap-2 rounded-full border border-emerald-300/20 bg-emerald-300/10 px-3 py-1 text-[11px] font-semibold text-emerald-200">
              <span className="size-1.5 rounded-full bg-emerald-300" aria-hidden="true" />
              {todayFa}
            </span>
            <h1 className="text-2xl font-extrabold leading-[1.5] tracking-tight sm:text-3xl">
              نمای کلی سامانهٔ واکیتاکی
            </h1>
            <p className="max-w-lg text-sm leading-7 text-emerald-100/70">
              وضعیت کاربران، کانال‌ها، رویدادهای امنیتی و زیرساخت لحظه‌ای. همهٔ اعداد از پاسخ زندهٔ بک‌اند
              می‌آیند و هر مقدار نامعلوم صریحاً «در دسترس نیست» نمایش داده می‌شود.
            </p>
          </div>
          <div className="flex flex-wrap gap-2">
            <Link to="/realtime">
              <Button className="bg-emerald-300 text-emerald-950 shadow-emerald-400/20 hover:brightness-105">
                زیرساخت لحظه‌ای
              </Button>
            </Link>
            <Link to="/security-events">
              <Button variant="outline" className="border-white/15 bg-white/[0.06] text-emerald-50 hover:bg-white/10">
                رویدادهای امنیتی
              </Button>
            </Link>
          </div>
        </div>
      </section>

      <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
        <StatCard
          title="کل کاربران"
          value={users.data?.length ?? null}
          hint="نفر"
          loading={users.isPending}
          unavailable={usersUnavailable}
          href="/users"
          tone="primary"
          icon={<Icon path="M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2M9 11a4 4 0 1 0 0-8 4 4 0 0 0 0 8Zm13 10v-2a4 4 0 0 0-3-3.87M16 3.13a4 4 0 0 1 0 7.75" />}
        />
        <StatCard
          title="کانال‌ها"
          value={channels.data?.length ?? null}
          hint="کانال"
          loading={channels.isPending}
          unavailable={channelsUnavailable}
          href="/channels"
          tone="teal"
          icon={<Icon path="M4.9 19.1C1 15.2 1 8.8 4.9 4.9c3.9-3.9 10.2-3.9 14.2 0 3.9 3.9 3.9 10.2 0 14.2M12 12l-2 2m2-2 2 2M12 7v10" />}
        />
        <StatCard
          title="کاربران غیرفعال"
          value={disabledUsers}
          hint="نفر"
          loading={users.isPending}
          unavailable={usersUnavailable}
          href="/users"
          tone="amber"
          icon={<Icon path="M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2M9 11a4 4 0 1 0 0-8 4 4 0 0 0 0 8ZM17 8l5 5m0-5-5 5" />}
        />
        <StatCard
          title="مدیران"
          value={adminUsers}
          hint="نفر"
          loading={users.isPending}
          unavailable={usersUnavailable}
          href="/access-control"
          tone="rose"
          icon={<Icon path="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10Zm0-13v5m0 4v.01" />}
        />
      </div>

      <div className="grid gap-4 lg:grid-cols-2">
        <Card>
          <CardHeader className="flex-row items-start justify-between space-y-0">
            <div className="space-y-1">
              <CardTitle>رویدادهای امنیتی بر اساس شدت</CardTitle>
              <CardDescription>
                {hasChartData ? `${formatNumber(events.data?.length ?? 0)} رویداد گزارش‌شده` : "داده منبع در دسترس نیست"}
              </CardDescription>
            </div>
            <Link to="/security-events" className="text-xs font-semibold text-primary hover:underline">
              همهٔ رویدادها
            </Link>
          </CardHeader>
          <CardContent>
            {eventsUnavailable ? (
              <UnavailableState title="داده رویدادها در دسترس نیست" reason="GET /admin/security-events داده قابل استفاده برنگرداند." />
            ) : hasChartData && (events.data?.length ?? 0) > 0 ? (
              <div className="h-64" role="img" aria-label="نمودار رویدادهای امنیتی بر اساس شدت">
                <ResponsiveContainer width="100%" height="100%">
                  <BarChart data={chartData}>
                    <CartesianGrid strokeDasharray="4 4" stroke="var(--color-border)" vertical={false} />
                    <XAxis dataKey="severity" stroke="var(--color-muted-foreground)" fontSize={11} tickLine={false} axisLine={false} />
                    <YAxis allowDecimals={false} stroke="var(--color-muted-foreground)" fontSize={11} tickLine={false} axisLine={false} width={28} />
                    <Tooltip
                      cursor={{ fill: "var(--color-muted)", opacity: 0.4 }}
                      contentStyle={{ background: "var(--color-card)", border: "1px solid var(--color-border)", borderRadius: 14, fontFamily: "inherit" }}
                      formatter={(value) => [value, "رویداد"]}
                    />
                    <Bar dataKey="count" fill="var(--color-primary)" radius={[8, 8, 0, 0]} maxBarSize={44} />
                  </BarChart>
                </ResponsiveContainer>
              </div>
            ) : (
              <p className="py-10 text-center text-sm text-muted-foreground">هنوز رویداد امنیتی ثبت نشده است.</p>
            )}
          </CardContent>
        </Card>

        <Card>
          <CardHeader className="flex-row items-start justify-between space-y-0">
            <div className="space-y-1">
              <CardTitle>وضعیت لحظه‌ای</CardTitle>
              <CardDescription>از GET /admin/realtime روی این نمونهٔ سرور</CardDescription>
            </div>
            <span className="inline-flex items-center gap-1.5 rounded-full bg-success/10 px-2.5 py-1 text-[11px] font-semibold text-success ring-1 ring-inset ring-success/20">
              <span className="size-1.5 rounded-full bg-success" aria-hidden="true" />
              زنده
            </span>
          </CardHeader>
          <CardContent className="space-y-4">
            {realtimeUnavailable ? (
              <UnavailableState title="وضعیت لحظه‌ای در دسترس نیست" reason="GET /admin/realtime داده قابل استفاده برنگرداند." />
            ) : (
              <>
                <div className="grid gap-3 sm:grid-cols-2">
                  <div className="rounded-2xl border border-border/60 bg-muted/30 p-4">
                    <p className="text-[11px] font-medium text-muted-foreground">اتصال‌های WebSocket</p>
                    {wsConnections === null ? (
                      <p className="mt-1 text-sm text-warning">در دسترس نیست</p>
                    ) : (
                      <p className="mt-1 text-3xl font-extrabold tabular-nums">{formatNumber(wsConnections)}</p>
                    )}
                  </div>
                  <div className="rounded-2xl border border-border/60 bg-muted/30 p-4">
                    <p className="text-[11px] font-medium text-muted-foreground">کف‌های صحبت فعال</p>
                    {activeFloors === null ? (
                      <p className="mt-1 text-sm text-warning">در دسترس نیست</p>
                    ) : (
                      <p className="mt-1 text-3xl font-extrabold tabular-nums">{formatNumber(activeFloors)}</p>
                    )}
                  </div>
                </div>
                <div className="flex flex-wrap items-center justify-between gap-2 rounded-2xl border border-primary/15 bg-primary/[0.045] px-4 py-3 text-xs">
                  <span className="text-muted-foreground">
                    سقف join و floor.request: {formatNumber(realtime.data?.ws_join_rate_limit ?? 0)} در هر{" "}
                    {formatNumber(realtime.data?.ws_join_rate_window_seconds ?? 0)} ثانیه برای هر دستگاه
                  </span>
                  <Link to="/realtime" className="font-semibold text-primary hover:underline">
                    جزئیات و اجاره‌ها →
                  </Link>
                </div>
              </>
            )}
          </CardContent>
        </Card>
      </div>

      <Card>
        <CardHeader className="flex-row items-center justify-between space-y-0">
          <CardTitle>آخرین رویدادهای امنیتی</CardTitle>
          <Link to="/security-events" className="text-xs font-semibold text-primary hover:underline">
            مشاهدهٔ همه
          </Link>
        </CardHeader>
        <CardContent>
          {eventsUnavailable ? (
            <UnavailableState />
          ) : (events.data?.length ?? 0) === 0 ? (
            <p className="py-6 text-center text-sm text-muted-foreground">رویدادی ثبت نشده است.</p>
          ) : (
            <ul className="divide-y divide-border/60">
              {events.data?.slice(0, 5).map((e) => (
                <li key={e.id} className="flex flex-wrap items-center justify-between gap-3 py-3">
                  <span className="flex min-w-0 items-center gap-3">
                    <span className="grid size-8 shrink-0 place-items-center rounded-xl bg-muted text-xs text-muted-foreground" aria-hidden="true">
                      ⚠
                    </span>
                    <span className="min-w-0">
                      <span className="block truncate text-sm font-medium">{securityEventLabel(e.type)}</span>
                      <span className="block font-mono text-[11px] text-muted-foreground" dir="ltr">
                        {e.type}
                      </span>
                    </span>
                  </span>
                  <span className="flex items-center gap-3 whitespace-nowrap text-xs text-muted-foreground">
                    {e.created_at && <span>{formatDateTime(e.created_at)}</span>}
                    <SeverityBadge severity={e.severity} />
                  </span>
                </li>
              ))}
            </ul>
          )}
        </CardContent>
      </Card>
    </div>
  );
}
