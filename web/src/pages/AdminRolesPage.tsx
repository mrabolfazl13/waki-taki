import { useState, type FormEvent } from "react";
import { useQueryClient } from "@tanstack/react-query";
import { api } from "../lib/api";
import { adminRoleInputSchema, userSchema } from "../lib/schemas";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "../components/ui/card";
import { Label, Select } from "../components/ui/input";
import { Badge } from "../components/ui/badge";
import { EmptyState, ErrorState, LoadingState } from "../components/ui/states";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "../components/ui/table";
import { useUsers } from "../lib/queries";
import { roleFa, statusFa } from "../lib/labels";

/**
 * Role assignment per the live backend contract: POST /admin/roles with
 * {user_id, role} returns the updated UserOut. There is no GET /admin/roles
 * (roles are the "user"/"admin" enum on accounts), so this page lists users
 * and lets an admin change a user's role.
 */
export default function AdminRolesPage() {
  const users = useUsers();
  const queryClient = useQueryClient();
  const [userId, setUserId] = useState("");
  const [role, setRole] = useState<"user" | "admin">("user");
  const [error, setError] = useState<string | null>(null);
  const [notice, setNotice] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const selectedUserId = userId || users.data?.[0]?.id || "";

  const assignRole = async (id: string, nextRole: "user" | "admin") => {
    setError(null);
    setNotice(null);
    setBusy(true);
    try {
      const body = adminRoleInputSchema.parse({ user_id: id.trim(), role: nextRole });
      const updated = await api("/admin/roles", userSchema, { method: "POST", body });
      setNotice(`نقش «${updated.display_name}» به ${roleFa(updated.role)} تغییر یافت.`);
      setUserId("");
      void queryClient.invalidateQueries({ queryKey: ["admin", "users"] });
    } catch (err) {
      setError(err instanceof Error ? err.message : "درخواست تغییر نقش ناموفق بود.");
    } finally {
      setBusy(false);
    }
  };

  const handleSet = async (e: FormEvent) => {
    e.preventDefault();
    if (!selectedUserId) return;
    await assignRole(selectedUserId, role);
  };

  return (
    <div className="space-y-4">
      <div>
        <h1 className="text-2xl font-semibold">نقش‌های مدیر</h1>
        <p className="text-sm text-muted-foreground">
          تعیین نقش از طریق POST /admin/roles؛ نقش‌ها همان enum سطح حساب («کاربر» یا «مدیر سیستم») هستند و
          جدول مجوز جداگانه‌ای برای هر نقش وجود ندارد.
        </p>
      </div>

      <Card className="rounded-2xl">
        <CardHeader>
          <CardTitle>تعیین نقش کاربر</CardTitle>
          <CardDescription>حساب و نقش موردنظر را انتخاب کنید؛ تغییر بلافاصله در گزارش حسابرسی ثبت می‌شود.</CardDescription>
        </CardHeader>
        <CardContent>
          {users.isPending ? (
            <LoadingState />
          ) : users.isError ? (
            <ErrorState message={users.error.message} onRetry={() => users.refetch()} />
          ) : (users.data?.length ?? 0) === 0 ? (
            <EmptyState title="کاربری وجود ندارد" description="سرور هیچ حسابی برای تعیین نقش گزارش نمی‌کند." />
          ) : (
            <form onSubmit={handleSet} className="flex flex-col gap-3 sm:flex-row sm:items-end">
              <div className="flex-1 space-y-1.5">
                <Label htmlFor="role-user">حساب کاربری</Label>
                <Select
                  id="role-user"
                  required
                  value={selectedUserId}
                  onChange={(e) => setUserId(e.target.value)}
                >
                  {users.data?.map((u) => (
                    <option key={u.id} value={u.id}>
                      {u.display_name} — {roleFa(u.role)} ({u.id.slice(0, 8)}…)
                    </option>
                  ))}
                </Select>
              </div>
              <div className="space-y-1.5 sm:w-44">
                <Label htmlFor="role-value">نقش جدید</Label>
                <Select
                  id="role-value"
                  value={role}
                  onChange={(e) => setRole(e.target.value === "admin" ? "admin" : "user")}
                >
                  <option value="user">{roleFa("user")}</option>
                  <option value="admin">{roleFa("admin")}</option>
                </Select>
              </div>
              <Button type="submit" disabled={busy || !selectedUserId}>
                {busy ? "در حال ذخیره…" : "اعمال نقش"}
              </Button>
            </form>
          )}
          {error && (
            <p className="mt-3 text-sm text-destructive" role="alert">
              {error}
            </p>
          )}
          {notice && (
            <p className="mt-3 text-sm text-success" role="status">
              {notice}
            </p>
          )}
        </CardContent>
      </Card>

      {users.isPending ? (
        <LoadingState />
      ) : users.isError ? (
        <ErrorState message={users.error.message} onRetry={() => users.refetch()} />
      ) : (users.data?.length ?? 0) === 0 ? (
        <EmptyState title="کاربری وجود ندارد" description="سرور هیچ حسابی گزارش نمی‌کند." />
      ) : (
        <Card className="rounded-2xl">
          <CardHeader>
            <CardTitle>حساب‌ها و نقش‌های فعلی</CardTitle>
            <CardDescription>{(users.data?.length ?? 0).toLocaleString("fa-IR")} حساب کاربری.</CardDescription>
          </CardHeader>
          <CardContent>
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>شناسه</TableHead>
                  <TableHead>نام نمایشی</TableHead>
                  <TableHead>نقش</TableHead>
                  <TableHead>وضعیت</TableHead>
                  <TableHead>
                    <span className="sr-only">عملیات</span>
                  </TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {users.data?.map((u) => (
                  <TableRow key={u.id}>
                    <TableCell className="font-mono text-xs" dir="ltr" title={u.id}>
                      {u.id.slice(0, 8)}…
                    </TableCell>
                    <TableCell className="font-medium">{u.display_name}</TableCell>
                    <TableCell>
                      <Badge variant={u.role === "admin" ? "default" : "secondary"}>{roleFa(u.role)}</Badge>
                    </TableCell>
                    <TableCell>
                      {u.disabled ? (
                        <Badge variant="destructive">{statusFa(true)}</Badge>
                      ) : (
                        <Badge variant="success">{statusFa(false)}</Badge>
                      )}
                    </TableCell>
                    <TableCell className="text-end">
                      <Button
                        size="sm"
                        variant="outline"
                        disabled={busy}
                        onClick={() => void assignRole(u.id, u.role === "admin" ? "user" : "admin")}
                        aria-label={`تغییر نقش ${u.display_name} به ${roleFa(u.role === "admin" ? "user" : "admin")}`}
                      >
                        {u.role === "admin" ? "تبدیل به کاربر" : "تبدیل به مدیر"}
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
