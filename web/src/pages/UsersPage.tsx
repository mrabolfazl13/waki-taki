import { useMemo, useState } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { useSetUserDisabled, useUsers } from "../lib/queries";
import { Badge } from "../components/ui/badge";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "../components/ui/card";
import { Input } from "../components/ui/input";
import { EmptyState, ErrorState, LoadingState } from "../components/ui/states";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "../components/ui/table";
import { roleFa } from "../lib/labels";
import { formatDate } from "../lib/utils";

export default function UsersPage() {
  const users = useUsers();
  const disable = useSetUserDisabled();
  const queryClient = useQueryClient();
  const [search, setSearch] = useState("");
  const [actionError, setActionError] = useState<string | null>(null);

  const filtered = useMemo(() => {
    const q = search.trim().toLowerCase();
    if (!q) return users.data ?? [];
    return users.data?.filter((u) => u.display_name.toLowerCase().includes(q) || u.id.toLowerCase().includes(q)) ?? [];
  }, [users.data, search]);

  const toggleDisabled = async (id: string, currentlyDisabled: boolean) => {
    setActionError(null);
    try {
      await disable.mutateAsync({ id, disabled: !currentlyDisabled });
    } catch {
      setActionError("به‌روزرسانی کاربر انجام نشد؛ سرور درخواست را نپذیرفت.");
      queryClient.invalidateQueries({ queryKey: ["admin", "users"] });
    }
  };

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h1 className="text-2xl font-bold">مدیریت کاربران</h1>
          <p className="text-sm text-muted-foreground">فهرست، جست‌وجو و غیرفعال‌سازی حساب کاربران.</p>
        </div>
        {users.isSuccess && (
          <Input
            type="search"
            aria-label="جست‌وجوی کاربران"
            placeholder="جست‌وجو بر اساس نام یا شناسه…"
            value={search}
            onChange={(e) => setSearch(e.target.value)}
            className="max-w-xs"
          />
        )}
      </div>

      {users.isPending ? (
        <LoadingState />
      ) : users.isError ? (
        <ErrorState message={users.error.message} onRetry={() => users.refetch()} />
      ) : filtered.length === 0 ? (
        search ? (
          <EmptyState title="کاربری یافت نشد" description={`هیچ کاربری با «${search}» مطابقت ندارد.`} />
        ) : (
          <EmptyState title="کاربری نیست" description="سرور هیچ کاربری گزارش نمی‌کند." />
        )
      ) : (
        <Card>
          <CardHeader>
            <CardTitle>کاربران</CardTitle>
            <CardDescription>{filtered.length.toLocaleString("fa-IR")} کاربر</CardDescription>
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
                  <TableHead>نام نمایشی</TableHead>
                  <TableHead>شناسه</TableHead>
                  <TableHead>نقش</TableHead>
                  <TableHead>وضعیت</TableHead>
                  <TableHead>تاریخ ساخت</TableHead>
                  <TableHead>
                    <span className="sr-only">عملیات</span>
                  </TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {filtered.map((u) => (
                  <TableRow key={u.id}>
                    <TableCell className="font-medium">{u.display_name}</TableCell>
                    <TableCell className="max-w-[16ch] truncate font-mono text-xs text-muted-foreground" title={u.id}>
                      {u.id}
                    </TableCell>
                    <TableCell>
                      <Badge variant={u.role === "admin" ? "default" : "secondary"}>{roleFa(u.role)}</Badge>
                    </TableCell>
                    <TableCell>
                      {u.disabled ? (
                        <Badge variant="destructive">غیرفعال</Badge>
                      ) : (
                        <Badge variant="success">فعال</Badge>
                      )}
                    </TableCell>
                    <TableCell className="text-muted-foreground">
                      {formatDate(u.created_at)}
                    </TableCell>
                    <TableCell className="text-end">
                      <Button
                        size="sm"
                        variant={u.disabled ? "outline" : "destructive"}
                        disabled={disable.isPending}
                        onClick={() => toggleDisabled(u.id, !!u.disabled)}
                        aria-label={u.disabled ? `فعال‌سازی ${u.display_name}` : `غیرفعال‌سازی ${u.display_name}`}
                      >
                        {u.disabled ? "فعال‌سازی" : "غیرفعال‌سازی"}
                      </Button>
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
