import { useAdminRealtime } from "../lib/queries";
import { Badge } from "../components/ui/badge";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "../components/ui/card";
import { EmptyState, ErrorState, LoadingState, UnavailableState } from "../components/ui/states";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "../components/ui/table";
import { FLOOR_STATE_META } from "../lib/labels";
import { formatDateTime, formatNumber, formatRemainingMs } from "../lib/utils";

function MetricCard({
  title,
  value,
  hint,
  unavailable,
}: {
  title: string;
  value: string | null;
  hint: string;
  unavailable?: boolean;
}) {
  return (
    <Card className="rounded-2xl">
      <CardHeader className="pb-1">
        <CardDescription>{title}</CardDescription>
      </CardHeader>
      <CardContent className="space-y-1">
        {unavailable || value === null ? (
          <p className="text-sm text-warning">در دسترس نیست</p>
        ) : (
          <p className="text-2xl font-bold tabular-nums">{value}</p>
        )}
        <p className="text-xs text-muted-foreground">{hint}</p>
      </CardContent>
    </Card>
  );
}

export default function RealtimePage() {
  const realtime = useAdminRealtime();

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h1 className="text-2xl font-semibold">زیرساخت لحظه‌ای</h1>
          <p className="text-sm text-muted-foreground">
            وضعیت زندهٔ WebSocket، محدودیت‌های نرخ فاز ۴ و اجاره‌های کف صحبت از GET /admin/realtime؛
            فقط مقادیر واقعی گزارش‌شده توسط سرور نمایش داده می‌شود.
          </p>
        </div>
        <div className="flex items-center gap-2">
          {realtime.data?.checked_at && (
            <span className="text-xs text-muted-foreground">
              آخرین به‌روزرسانی: {formatDateTime(realtime.data.checked_at)}
            </span>
          )}
          <Button variant="outline" size="sm" onClick={() => realtime.refetch()} disabled={realtime.isFetching}>
            {realtime.isFetching ? "در حال تازه‌سازی…" : "تازه‌سازی"}
          </Button>
        </div>
      </div>

      {realtime.isPending ? (
        <LoadingState label="در حال خواندن وضعیت لحظه‌ای…" />
      ) : realtime.isError ? (
        <ErrorState message={realtime.error.message} onRetry={() => realtime.refetch()} />
      ) : (
        <>
          <div className="grid gap-4 sm:grid-cols-2 xl:grid-cols-4">
            <MetricCard
              title="اتصال‌های WebSocket (این نمونه)"
              value={
                realtime.data.ws_connections === null ? null : formatNumber(realtime.data.ws_connections)
              }
              unavailable={realtime.data.ws_connections === null}
              hint="تعداد سوکت‌های فعال روی این نمونهٔ سرور"
            />
            <MetricCard
              title="کف‌های فعال"
              value={
                realtime.data.active_floor_count === null
                  ? null
                  : formatNumber(realtime.data.active_floor_count)
              }
              unavailable={realtime.data.active_floor_count === null}
              hint={`مدت هر اجاره ${formatNumber(realtime.data.floor_lease_seconds)} ثانیه · ظرفیت صف ${formatNumber(realtime.data.floor_queue_depth)}`}
            />
            <MetricCard
              title="سقف فریم join در WS"
              value={formatNumber(realtime.data.ws_join_rate_limit)}
              hint={`حداکثر ${formatNumber(realtime.data.ws_join_rate_limit)} فریم در هر ${formatNumber(realtime.data.ws_join_rate_window_seconds)} ثانیه برای هر دستگاه`}
            />
            <MetricCard
              title="سقف floor.request در WS"
              value={formatNumber(realtime.data.ws_floor_rate_limit)}
              hint={`حداکثر ${formatNumber(realtime.data.ws_floor_rate_limit)} درخواست در هر ${formatNumber(realtime.data.ws_floor_rate_window_seconds)} ثانیه برای هر دستگاه`}
            />
          </div>

          <Card className="rounded-2xl">
            <CardHeader>
              <CardTitle>اجاره‌های کف صحبت (Redis)</CardTitle>
              <CardDescription>
                وضعیت واقعی کلیدهای <code className="font-mono text-xs" dir="ltr">floor:*</code> و طول صف{" "}
                <code className="font-mono text-xs" dir="ltr">floorq:*</code>.
              </CardDescription>
            </CardHeader>
            <CardContent>
              {!realtime.data.redis_ok || realtime.data.floor_leases === null ? (
                <UnavailableState
                  title="وضعیت Redis در دسترس نیست"
                  reason="سرور نتوانست اجاره‌های کف صحبت را از Redis بخواند؛ مقدار صفر نمایش داده نمی‌شود."
                />
              ) : realtime.data.floor_leases.length === 0 ? (
                <EmptyState
                  title="اجارهٔ کف صحبتی ثبت نشده است"
                  description="در حال حاضر هیچ کانالی در Redis کف صحبت فعال، منقضی یا در انتظار ندارد."
                />
              ) : (
                <Table>
                  <TableHeader>
                    <TableRow>
                      <TableHead>کانال</TableHead>
                      <TableHead>وضعیت</TableHead>
                      <TableHead>دارندهٔ کف</TableHead>
                      <TableHead>زمان باقی‌مانده</TableHead>
                      <TableHead>صف</TableHead>
                      <TableHead>Epoch</TableHead>
                      <TableHead>وضعیت کانال</TableHead>
                    </TableRow>
                  </TableHeader>
                  <TableBody>
                    {realtime.data.floor_leases.map((lease) => {
                      const stateMeta = FLOOR_STATE_META[lease.state] ?? {
                        label: lease.state,
                        variant: "outline" as const,
                      };
                      return (
                        <TableRow key={lease.channel_id}>
                          <TableCell>
                            <div className="font-medium">{lease.channel_name ?? "کانال بدون نام"}</div>
                            <div
                              className="max-w-[18ch] truncate font-mono text-xs text-muted-foreground"
                              title={lease.channel_id}
                              dir="ltr"
                            >
                              {lease.channel_id}
                            </div>
                          </TableCell>
                          <TableCell>
                            <Badge variant={stateMeta.variant}>{stateMeta.label}</Badge>
                          </TableCell>
                          <TableCell>
                            {lease.holder_device_id ? (
                              <span
                                className="font-mono text-xs text-muted-foreground"
                                title={lease.holder_device_id}
                                dir="ltr"
                              >
                                {lease.holder_device_id}
                              </span>
                            ) : (
                              "—"
                            )}
                          </TableCell>
                          <TableCell className="whitespace-nowrap tabular-nums">
                            {formatRemainingMs(lease.remaining_ms)}
                          </TableCell>
                          <TableCell className="tabular-nums">
                            {formatNumber(lease.queue_length)} دستگاه
                          </TableCell>
                          <TableCell className="tabular-nums">{lease.epoch ?? "—"}</TableCell>
                          <TableCell>
                            {lease.channel_enabled === undefined || lease.channel_enabled === null ? (
                              "—"
                            ) : lease.channel_enabled ? (
                              <Badge variant="success">باز</Badge>
                            ) : (
                              <Badge variant="secondary">بسته</Badge>
                            )}
                          </TableCell>
                        </TableRow>
                      );
                    })}
                  </TableBody>
                </Table>
              )}
            </CardContent>
          </Card>

          <Card className="rounded-2xl">
            <CardHeader>
              <CardTitle>اتصال‌های WebSocket به تفکیک کانال</CardTitle>
              <CardDescription>
                شمارندهٔ اتصال‌های فعال هر کانال روی این نمونهٔ سرور (بدون استنتاج یا جمع چند نمونه).
              </CardDescription>
            </CardHeader>
            <CardContent>
              {realtime.data.ws_channel_counts === null ? (
                <UnavailableState
                  title="شمارندهٔ کانال‌ها در دسترس نیست"
                  reason="Hub لحظه‌ای روی این نمونه در دسترس نبود؛ عددی نمایش داده نمی‌شود."
                />
              ) : realtime.data.ws_channel_counts.length === 0 ? (
                <EmptyState
                  title="کانال متصلی وجود ندارد"
                  description="هیچ سوکت WebSocket فعالی به کانالی روی این نمونه متصل نیست."
                />
              ) : (
                <Table>
                  <TableHeader>
                    <TableRow>
                      <TableHead>کانال</TableHead>
                      <TableHead>اتصال‌های فعال</TableHead>
                    </TableRow>
                  </TableHeader>
                  <TableBody>
                    {realtime.data.ws_channel_counts.map((row) => (
                      <TableRow key={row.channel_id}>
                        <TableCell>
                          <div className="font-medium">{row.channel_name ?? "کانال بدون نام"}</div>
                          <div className="font-mono text-xs text-muted-foreground" dir="ltr">
                            {row.channel_id}
                          </div>
                        </TableCell>
                        <TableCell className="tabular-nums">{formatNumber(row.connections)}</TableCell>
                      </TableRow>
                    ))}
                  </TableBody>
                </Table>
              )}
            </CardContent>
          </Card>

          <p className="text-xs text-muted-foreground">
            محدودیت‌های join و floor.request از همان پنجرهٔ ثابت ۱۰ ثانیه‌ای کف صحبت استفاده می‌کنند و برای هر
            دستگاه جداگانه اعمال می‌شوند؛ نقض آن‌ها به‌صورت رویداد امنیتی در صفحهٔ «رویدادهای امنیتی» ثبت می‌شود.
          </p>
        </>
      )}
    </div>
  );
}
