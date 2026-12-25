import { Link } from "react-router-dom";
import { Bar, BarChart, CartesianGrid, ResponsiveContainer, Tooltip, XAxis, YAxis } from "recharts";
import { useAdminRealtime, useChannels, useSecurityEvents, useUsers } from "../lib/queries";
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
}: {
  title: string;
  value: number | null;
  hint?: string;
  loading: boolean;
  unavailable: boolean;
  href: string;
}) {
  return (
    <Card className="rounded-2xl transition-shadow hover:shadow-md">
      <CardHeader className="pb-1">
        <CardDescription className="flex items-center justify-between">
          <Link to={href} className="hover:underline">
            {title}
          </Link>
          <Link to={href} className="text-xs opacity-50" aria-hidden="true">
            ←
          </Link>
        </CardDescription>
      </CardHeader>
      <CardContent>
        {loading ? (
          <div className="h-9 w-16 animate-pulse rounded bg-muted" aria-hidden="true" />
        ) : unavailable ? (
          <span className="text-sm text-warning">در دسترس نیست</span>
        ) : (
          <div className="flex items-baseline gap-2">
            <span className="text-3xl font-bold tabular-nums">{value === null ? "—" : formatNumber(value)}</span>
            {hint && <span className="text-xs text-muted-foreground">{hint}</span>}
          </div>
        )}
      </CardContent>
    </Card>
  );
}

const SEVERITY_ORDER = ["critical", "high", "medium", "low", "info"] as const;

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

  return (
    <div className="space-y-6">
      <div>
        <h1 className="text-2xl font-bold">داشبورد</h1>
        <p className="text-sm text-muted-foreground">نمای کلی لحظه‌ای از وضعیت سامانه.</p>
      </div>

      <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
        <StatCard title="کل کاربران" value={users.data?.length ?? null} hint="نفر" loading={users.isPending} unavailable={usersUnavailable} href="/users" />
        <StatCard title="کانال‌ها" value={channels.data?.length ?? null} hint="کانال" loading={channels.isPending} unavailable={channelsUnavailable} href="/channels" />
        <StatCard title="کاربران غیرفعال" value={disabledUsers} hint="نفر" loading={users.isPending} unavailable={usersUnavailable} href="/users" />
        <StatCard title="مدیران" value={adminUsers} hint="نفر" loading={users.isPending} unavailable={usersUnavailable} href="/access-control" />
      </div>

      <div className="grid gap-4 lg:grid-cols-2">
        <Card className="rounded-2xl">
          <CardHeader>
            <CardTitle>رویدادهای امنیتی بر اساس شدت</CardTitle>
            <CardDescription>
              {hasChartData ? `${formatNumber(events.data?.length ?? 0)} رویداد گزارش‌شده` : "داده منبع در دسترس نیست"}
            </CardDescription>
          </CardHeader>
          <CardContent>
            {eventsUnavailable ? (
              <UnavailableState title="داده رویدادها در دسترس نیست" reason="GET /admin/security-events داده قابل استفاده برنگرداند." />
            ) : hasChartData && (events.data?.length ?? 0) > 0 ? (
              <div className="h-64" role="img" aria-label="نمودار رویدادهای امنیتی بر اساس شدت">
                <ResponsiveContainer width="100%" height="100%">
                  <BarChart data={chartData}>
                    <CartesianGrid strokeDasharray="3 3" stroke="var(--color-border)" />
                    <XAxis dataKey="severity" stroke="var(--color-muted-foreground)" fontSize={12} />
                    <YAxis allowDecimals={false} stroke="var(--color-muted-foreground)" fontSize={12} />
                    <Tooltip
                      contentStyle={{ background: "var(--color-card)", border: "1px solid var(--color-border)", borderRadius: 8 }}
                      formatter={(value) => [value, "رویداد"]}
                    />
                    <Bar dataKey="count" fill="var(--color-primary)" radius={6} />
                  </BarChart>
                </ResponsiveContainer>
              </div>
            ) : (
              <p className="py-8 text-center text-sm text-muted-foreground">
                هنوز رویداد امنیتی ثبت نشده است.
              </p>
            )}
          </CardContent>
        </Card>

        <Card className="rounded-2xl">
          <CardHeader>
            <CardTitle>اتصال‌های لحظه‌ای</CardTitle>
            <CardDescription>وضعیت زنده از GET /admin/realtime (این نمونهٔ سرور)</CardDescription>
          </CardHeader>
          <CardContent>
            {realtimeUnavailable ? (
              <UnavailableState title="وضعیت لحظه‌ای در دسترس نیست" reason="GET /admin/realtime داده قابل استفاده برنگرداند." />
            ) : (
              <div className="grid grid-cols-2 gap-4">
                <div>
                  <p className="text-xs text-muted-foreground">اتصال‌های WebSocket</p>
                  {wsConnections === null ? (
                    <p className="text-sm text-warning">در دسترس نیست</p>
                  ) : (
                    <p className="text-3xl font-bold tabular-nums">{formatNumber(wsConnections)}</p>
                  )}
                </div>
                <div>
                  <p className="text-xs text-muted-foreground">کف‌های فعال</p>
                  {activeFloors === null ? (
                    <p className="text-sm text-warning">در دسترس نیست</p>
                  ) : (
                    <p className="text-3xl font-bold tabular-nums">{formatNumber(activeFloors)}</p>
                  )}
                </div>
              </div>
            )}
            <div className="mt-3 text-sm">
              <Link to="/realtime" className="text-primary hover:underline">
                زیرساخت لحظه‌ای و اجاره‌های کف →
              </Link>
            </div>
          </CardContent>
        </Card>
      </div>

      <Card className="rounded-2xl">
        <CardHeader>
          <CardTitle>آخرین رویدادهای امنیتی</CardTitle>
        </CardHeader>
        <CardContent>
          {eventsUnavailable ? (
            <UnavailableState />
          ) : (events.data?.length ?? 0) === 0 ? (
            <p className="py-6 text-center text-sm text-muted-foreground">رویدادی ثبت نشده است.</p>
          ) : (
            <ul className="divide-y divide-border">
              {events.data?.slice(0, 5).map((e) => (
                <li key={e.id} className="flex items-center justify-between gap-3 py-2.5">
                  <span className="min-w-0">
                    <span className="block truncate text-sm">{securityEventLabel(e.type)}</span>
                    <span className="block font-mono text-[11px] text-muted-foreground" dir="ltr">
                      {e.type}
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
