import { useMemo, useState } from "react";
import { useAuditLogs } from "../lib/queries";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "../components/ui/card";
import { Input } from "../components/ui/input";
import { EmptyState, ErrorState, LoadingState } from "../components/ui/states";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "../components/ui/table";
import { auditActionHint, auditActionLabel } from "../lib/labels";
import { formatDateTime, formatDetail, formatNumber } from "../lib/utils";

export default function AuditLogsPage() {
  const logs = useAuditLogs();
  const [search, setSearch] = useState("");

  const filtered = useMemo(() => {
    const data = logs.data ?? [];
    const q = search.trim().toLowerCase();
    if (!q) return data;
    return data.filter((log) =>
      [log.action, auditActionLabel(log.action), log.target ?? "", log.actor_admin_id ?? "", formatDetail(log.detail)]
        .join(" ")
        .toLowerCase()
        .includes(q),
    );
  }, [logs.data, search]);

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div>
          <h1 className="text-2xl font-semibold">گزارش حسابرسی</h1>
          <p className="text-sm text-muted-foreground">
            اقدامات مدیریتی ثبت‌شده توسط بک‌اند (GET /admin/audit) با عنوان فارسی و کد خام برای عیب‌یابی.
          </p>
        </div>
        {logs.isSuccess && (
          <Input
            type="search"
            aria-label="جست‌وجوی گزارش حسابرسی"
            placeholder="اقدام، هدف، مدیر یا جزئیات…"
            value={search}
            onChange={(e) => setSearch(e.target.value)}
            className="max-w-xs"
          />
        )}
      </div>

      {logs.isPending ? (
        <LoadingState />
      ) : logs.isError ? (
        <ErrorState message={logs.error.message} onRetry={() => logs.refetch()} />
      ) : (logs.data?.length ?? 0) === 0 ? (
        <EmptyState title="رکورد حسابرسی وجود ندارد" description="سرور هیچ رکورد گزارش حسابرسی ثبت نکرده است." />
      ) : filtered.length === 0 ? (
        <EmptyState title="رکوردی یافت نشد" description={`هیچ رکوردی با «${search}» مطابقت ندارد.`} />
      ) : (
        <Card>
          <CardHeader>
            <CardTitle>رکوردها</CardTitle>
            <CardDescription>
              {formatNumber(filtered.length)} رکورد از {formatNumber(logs.data?.length ?? 0)} رکورد
              {search ? " (فیلترشده)" : ""}
            </CardDescription>
          </CardHeader>
          <CardContent>
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>اقدام</TableHead>
                  <TableHead>انجام‌دهنده (مدیر)</TableHead>
                  <TableHead>هدف</TableHead>
                  <TableHead>جزئیات</TableHead>
                  <TableHead>زمان ثبت</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {filtered.map((l) => (
                  <TableRow key={l.id}>
                    <TableCell className="min-w-[14rem]">
                      <div className="font-medium">{auditActionLabel(l.action)}</div>
                      <div className="font-mono text-[11px] text-muted-foreground" dir="ltr">
                        {l.action}
                      </div>
                      <div className="mt-0.5 text-xs text-muted-foreground">{auditActionHint(l.action)}</div>
                    </TableCell>
                    <TableCell>
                      <span className="block max-w-[16ch] truncate font-mono text-xs text-muted-foreground" title={l.actor_admin_id ?? undefined} dir="ltr">
                        {l.actor_admin_id ?? "—"}
                      </span>
                    </TableCell>
                    <TableCell className="text-muted-foreground" dir="ltr">
                      {l.target ?? "—"}
                    </TableCell>
                    <TableCell className="max-w-[26ch]">
                      <pre className="max-h-24 overflow-auto whitespace-pre-wrap break-all rounded bg-muted/50 p-1.5 text-[11px] text-muted-foreground" dir="ltr">
                        {formatDetail(l.detail)}
                      </pre>
                    </TableCell>
                    <TableCell className="whitespace-nowrap text-muted-foreground">
                      {l.created_at ? formatDateTime(l.created_at) : "—"}
                    </TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </CardContent>
        </Card>
      )}
    </div>
  );
}
