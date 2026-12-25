import { useMemo, useState } from "react";
import { useSecurityEvents } from "../lib/queries";
import { SeverityBadge } from "../components/ui/badge";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "../components/ui/card";
import { Input, Label, Select } from "../components/ui/input";
import { EmptyState, ErrorState, LoadingState } from "../components/ui/states";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "../components/ui/table";
import { PageHeader } from "../components/ui/page-header";
import {
  SECURITY_EVENT_TYPES,
  securityEventHint,
  securityEventLabel,
  severityFa,
} from "../lib/labels";
import { formatDateTime, formatDetail, formatNumber } from "../lib/utils";

const SEVERITIES = ["all", "critical", "high", "medium", "low", "info"] as const;

export default function SecurityEventsPage() {
  const events = useSecurityEvents();
  const [severity, setSeverity] = useState<(typeof SEVERITIES)[number]>("all");
  const [eventType, setEventType] = useState<string>("all");
  const [search, setSearch] = useState("");

  const typeOptions = useMemo(() => {
    const seen = new Set<string>(SECURITY_EVENT_TYPES);
    for (const event of events.data ?? []) seen.add(event.type);
    return Array.from(seen).sort();
  }, [events.data]);

  const filtered = useMemo(() => {
    if (!events.data) return null;
    const q = search.trim().toLowerCase();
    return events.data.filter((event) => {
      if (severity !== "all" && event.severity.toLowerCase() !== severity) return false;
      if (eventType !== "all" && event.type !== eventType) return false;
      if (!q) return true;
      const haystack = [
        event.type,
        securityEventLabel(event.type),
        securityEventHint(event.type),
        event.channel_id ?? "",
        event.user_id ?? "",
        formatDetail(event.detail),
      ]
        .join(" ")
        .toLowerCase();
      return haystack.includes(q);
    });
  }, [events.data, severity, eventType, search]);

  return (
    <div className="space-y-4">
      <PageHeader
        eyebrow="امنیت"
        title="رویدادهای امنیتی"
        description="رویدادهای ثبت‌شده توسط سرور، شامل محدودیت‌های نرخ WebSocket (فاز ۴) و بازپخش/عدم تطابق Epoch؛ کد خام هر رویداد برای عیب‌یابی در کنار عنوان فارسی نمایش داده می‌شود."
        actions={
          events.isSuccess ? (
            <div className="flex flex-wrap items-end gap-2">
              <div className="space-y-1">
                <Label htmlFor="severity-filter">شدت</Label>
                <Select
                  id="severity-filter"
                  value={severity}
                  onChange={(e) => setSeverity(e.target.value as (typeof SEVERITIES)[number])}
                  className="w-36"
                >
                  {SEVERITIES.map((s) => (
                    <option key={s} value={s}>
                      {s === "all" ? "همهٔ شدت‌ها" : severityFa(s)}
                    </option>
                  ))}
                </Select>
              </div>
              <div className="space-y-1">
                <Label htmlFor="type-filter">نوع رویداد</Label>
                <Select
                  id="type-filter"
                  value={eventType}
                  onChange={(e) => setEventType(e.target.value)}
                  className="w-56"
                >
                  <option value="all">همهٔ انواع</option>
                  {typeOptions.map((type) => (
                    <option key={type} value={type}>
                      {securityEventLabel(type)}
                    </option>
                  ))}
                </Select>
              </div>
              <div className="space-y-1">
                <Label htmlFor="event-search">جست‌وجو</Label>
                <Input
                  id="event-search"
                  type="search"
                  placeholder="نوع، کانال، کاربر یا جزئیات…"
                  value={search}
                  onChange={(e) => setSearch(e.target.value)}
                  className="w-56"
                />
              </div>
            </div>
          ) : undefined
        }
      />

      {events.isPending ? (
        <LoadingState />
      ) : events.isError ? (
        <ErrorState message={events.error.message} onRetry={() => events.refetch()} />
      ) : filtered === null || filtered.length === 0 ? (
        <EmptyState
          title={events.data && events.data.length > 0 ? "رویدادی با این فیلتر یافت نشد" : "رویداد امنیتی ثبت نشده است"}
          description={
            events.data && events.data.length > 0
              ? "فیلترهای شدت، نوع یا جست‌وجو را تغییر دهید."
              : "سرور هیچ رویداد امنیتی ثبت‌شده‌ای گزارش نمی‌کند."
          }
        />
      ) : (
        <Card>
          <CardHeader>
            <CardTitle>فهرست رویدادها</CardTitle>
            <CardDescription>
              {formatNumber(filtered.length)} رویداد از {formatNumber(events.data?.length ?? 0)} رویداد دریافتی
              {search || severity !== "all" || eventType !== "all" ? " (فیلترشده)" : ""}
            </CardDescription>
          </CardHeader>
          <CardContent>
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>رویداد</TableHead>
                  <TableHead>شدت</TableHead>
                  <TableHead>کانال</TableHead>
                  <TableHead>کاربر</TableHead>
                  <TableHead>جزئیات</TableHead>
                  <TableHead>زمان ثبت</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {filtered.map((e) => (
                  <TableRow key={e.id}>
                    <TableCell className="min-w-[16rem]">
                      <div className="font-medium">{securityEventLabel(e.type)}</div>
                      <div className="font-mono text-[11px] text-muted-foreground" dir="ltr">
                        {e.type}
                      </div>
                      <div className="mt-0.5 text-xs text-muted-foreground">{securityEventHint(e.type)}</div>
                    </TableCell>
                    <TableCell>
                      <SeverityBadge severity={e.severity} />
                    </TableCell>
                    <TableCell>
                      <span className="block max-w-[16ch] truncate font-mono text-xs text-muted-foreground" title={e.channel_id ?? undefined} dir="ltr">
                        {e.channel_id ?? "—"}
                      </span>
                    </TableCell>
                    <TableCell>
                      <span className="block max-w-[16ch] truncate font-mono text-xs text-muted-foreground" title={e.user_id ?? undefined} dir="ltr">
                        {e.user_id ?? "—"}
                      </span>
                    </TableCell>
                    <TableCell className="max-w-[26ch]">
                      <pre className="max-h-24 overflow-auto whitespace-pre-wrap break-all rounded bg-muted/50 p-1.5 text-[11px] text-muted-foreground" dir="ltr">
                        {formatDetail(e.detail)}
                      </pre>
                    </TableCell>
                    <TableCell className="whitespace-nowrap text-muted-foreground">
                      {e.created_at ? formatDateTime(e.created_at) : "—"}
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
