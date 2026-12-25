import { useQuery } from "@tanstack/react-query";
import { z } from "zod";
import { apiPublic } from "../lib/api";
import { useAdminHealth } from "../lib/queries";
import { Badge } from "../components/ui/badge";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "../components/ui/card";
import { EmptyState, ErrorState, LoadingState, UnavailableState } from "../components/ui/states";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "../components/ui/table";

const livenessSchema = z.object({
  status: z.string().optional(),
}).passthrough();

function renderValue(key: string, v: string | number | boolean | null): React.ReactNode {
  if (v === null) return <span className="text-xs text-warning">بدون مقدار</span>;
  if (typeof v === "boolean") {
    return (
      <Badge variant={v ? "success" : "destructive"}>
        {key === "redis" ? (v ? "متصل" : "قطع") : v ? "بله" : "خیر"}
      </Badge>
    );
  }
  if (key === "status" && v === "ok") return <Badge variant="success">سالم</Badge>;
  if (typeof v === "number") return <span className="tabular-nums">{v.toLocaleString("fa-IR")}</span>;
  return <span dir="auto">{String(v)}</span>;
}

export default function ServerHealthPage() {
  const adminHealth = useAdminHealth();
  const liveness = useQuery({
    queryKey: ["public", "health"],
    queryFn: () => apiPublic("/health", livenessSchema),
    refetchInterval: 15000,
  });

  const entries = adminHealth.data ? Object.entries(adminHealth.data) : [];

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-start justify-between gap-3">
        <div>
          <h1 className="text-2xl font-semibold">سلامت سرور</h1>
          <p className="text-sm text-muted-foreground">
            بررسی زنده بودن سرویس (GET /health) و جزئیات مدیریتی (GET /admin/health) که هر ۱۵ ثانیه تازه می‌شوند.
            برای شمارنده‌های WebSocket و اجاره‌های کف به صفحهٔ «زیرساخت لحظه‌ای» بروید.
          </p>
        </div>
        <Button
          variant="outline"
          size="sm"
          onClick={() => {
            void liveness.refetch();
            void adminHealth.refetch();
          }}
          disabled={liveness.isFetching || adminHealth.isFetching}
        >
          {liveness.isFetching || adminHealth.isFetching ? "در حال تازه‌سازی…" : "تازه‌سازی"}
        </Button>
      </div>

      <Card className="rounded-2xl">
        <CardHeader>
          <CardTitle>بررسی زنده بودن سرویس</CardTitle>
          <CardDescription>GET /health — عمداً هیچ جزئیاتی برنمی‌گرداند.</CardDescription>
        </CardHeader>
        <CardContent>
          {liveness.isPending ? (
            <LoadingState />
          ) : liveness.isError ? (
            <ErrorState message={liveness.error.message} onRetry={() => liveness.refetch()} />
          ) : (
            <div className="flex items-center gap-3">
              <Badge variant="success">در دسترس</Badge>
              {typeof liveness.data.status === "string" && (
                <span className="text-sm text-muted-foreground">
                  وضعیت سرور: {liveness.data.status === "ok" ? "سالم" : liveness.data.status}
                </span>
              )}
            </div>
          )}
        </CardContent>
      </Card>

      <Card className="rounded-2xl">
        <CardHeader>
          <CardTitle>جزئیات سلامت (مدیر)</CardTitle>
          <CardDescription>GET /admin/health — فقط سنجه‌های واقعی گزارش‌شده توسط سرور.</CardDescription>
        </CardHeader>
        <CardContent>
          {adminHealth.isPending ? (
            <LoadingState />
          ) : adminHealth.isError ? (
            <ErrorState message={adminHealth.error.message} onRetry={() => adminHealth.refetch()} />
          ) : entries.length === 0 ? (
            <EmptyState title="سنجه‌ای گزارش نشده" description="نقطهٔ پایانی سلامت مجموعهٔ سنجه‌های خالی برگرداند." />
          ) : (
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>سنجه</TableHead>
                  <TableHead>مقدار</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {entries.map(([key, value]) => (
                  <TableRow key={key}>
                    <TableCell className="font-mono text-xs" dir="ltr">{key}</TableCell>
                    <TableCell>{renderValue(key, value)}</TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          )}
        </CardContent>
      </Card>

      {adminHealth.isSuccess && entries.length === 0 && (
        <UnavailableState title="سنجه‌ای در دسترس نیست" reason="پاسخ GET /admin/health یک شیء خالی بود." />
      )}
    </div>
  );
}
