import { useMemo, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { useChannels, useDeleteChannel } from "../lib/queries";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "../components/ui/card";
import { Input } from "../components/ui/input";
import { EmptyState, ErrorState, LoadingState } from "../components/ui/states";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "../components/ui/table";
import { formatDate } from "../lib/utils";

export default function ChannelsPage() {
  const channels = useChannels();
  const del = useDeleteChannel();
  const queryClient = useQueryClient();
  const [search, setSearch] = useState("");
  const [actionError, setActionError] = useState<string | null>(null);
  const [confirmId, setConfirmId] = useState<string | null>(null);

  const filtered = useMemo(() => {
    const q = search.trim().toLowerCase();
    if (!q) return channels.data ?? [];
    return channels.data?.filter((c) => c.name.toLowerCase().includes(q) || c.id.toLowerCase().includes(q)) ?? [];
  }, [channels.data, search]);

  const handleDelete = async (id: string, name: string) => {
    setActionError(null);
    try {
      await del.mutateAsync(id);
      setConfirmId(null);
    } catch {
      setConfirmId(null);
      setActionError(`حذف کانال «${name}» انجام نشد.`);
      queryClient.invalidateQueries({ queryKey: ["admin", "channels"] });
    }
  };

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-2xl font-bold">مدیریت کانال‌ها</h1>
          <p className="text-sm text-muted-foreground">کانال‌ها با تعداد اعضای گزارش‌شده از سرور.</p>
        </div>
        {channels.isSuccess && (
          <Input
            type="search"
            aria-label="جست‌وجوی کانال‌ها"
            placeholder="جست‌وجو بر اساس نام یا شناسه…"
            value={search}
            onChange={(e) => setSearch(e.target.value)}
            className="max-w-xs"
          />
        )}
      </div>

      {channels.isPending ? (
        <LoadingState />
      ) : channels.isError ? (
        <ErrorState message={channels.error.message} onRetry={() => channels.refetch()} />
      ) : filtered.length === 0 ? (
        <EmptyState
          title={search ? "کانالی یافت نشد" : "کانالی نیست"}
          description={search ? `هیچ کانالی با «${search}» مطابقت ندارد.` : "سرور هیچ کانالی گزارش نمی‌کند."}
        />
      ) : (
        <Card>
          <CardHeader>
            <CardTitle>کانال‌ها</CardTitle>
            <CardDescription>{filtered.length.toLocaleString("fa-IR")} کانال</CardDescription>
          </CardHeader>
          <CardContent>
            {actionError && (
              <p className="mb-3 text-sm text-destructive" role="alert">
                {actionError}
              </p>
            )}
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>نام</TableHead>
                  <TableHead>شناسه</TableHead>
                  <TableHead>اعضا</TableHead>
                  <TableHead>دورهٔ رمزنگاری (Epoch)</TableHead>
                  <TableHead>تاریخ ساخت</TableHead>
                  <TableHead>
                    <span className="sr-only">عملیات</span>
                  </TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {filtered.map((c) => (
                  <TableRow key={c.id}>
                    <TableCell className="font-medium">{c.name}</TableCell>
                    <TableCell className="max-w-[16ch] truncate font-mono text-xs text-muted-foreground" title={c.id}>
                      {c.id}
                    </TableCell>
                    <TableCell>
                      {c.member_count !== undefined ? (
                        <span className="tabular-nums">{c.member_count.toLocaleString("fa-IR")}</span>
                      ) : (
                        <span className="text-xs text-warning" title="سرور تعداد اعضا را گزارش نکرده است">
                          نامشخص
                        </span>
                      )}
                    </TableCell>
                    <TableCell className="tabular-nums">
                      {c.epoch !== undefined ? c.epoch.toLocaleString("fa-IR") : "—"}
                    </TableCell>
                    <TableCell className="text-muted-foreground">
                      {formatDate(c.created_at)}
                    </TableCell>
                    <TableCell className="text-end">
                      {confirmId === c.id ? (
                        <div className="flex flex-wrap items-center justify-end gap-1.5">
                          <span className="text-xs text-muted-foreground">حذف «{c.name}»؟</span>
                          <Button
                            size="sm"
                            variant="destructive"
                            disabled={del.isPending}
                            onClick={() => void handleDelete(c.id, c.name)}
                          >
                            تأیید حذف
                          </Button>
                          <Button size="sm" variant="ghost" disabled={del.isPending} onClick={() => setConfirmId(null)}>
                            انصراف
                          </Button>
                        </div>
                      ) : (
                        <Button
                          size="sm"
                          variant="destructive"
                          disabled={del.isPending}
                          onClick={() => setConfirmId(c.id)}
                          aria-label={`حذف کانال ${c.name}`}
                        >
                          حذف
                        </Button>
                      )}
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
