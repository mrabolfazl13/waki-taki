import { Link } from "react-router-dom";
import { useUsers } from "../lib/queries";
import { Badge } from "../components/ui/badge";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "../components/ui/card";
import { EmptyState, ErrorState, LoadingState } from "../components/ui/states";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "../components/ui/table";
import { roleFa, statusFa } from "../lib/labels";
import { formatNumber } from "../lib/utils";
import { TruncatedId } from "./GenericListPage";

export default function AccessControlPage() {
  const users = useUsers();
  const admins = users.data?.filter((u) => u.role === "admin") ?? [];

  return (
    <div className="space-y-4">
      <div>
        <h1 className="text-2xl font-semibold">کنترل دسترسی</h1>
        <p className="text-sm text-muted-foreground">
          مدیران سیستم و سطح دسترسی آن‌ها بر اساس فهرست زندهٔ کاربران؛ تغییر نقش‌ها از صفحهٔ «نقش‌های مدیر» انجام
          می‌شود.
        </p>
      </div>

      {users.isPending ? (
        <LoadingState />
      ) : users.isError ? (
        <ErrorState message={users.error.message} onRetry={() => users.refetch()} />
      ) : (users.data?.length ?? 0) === 0 ? (
        <EmptyState title="کاربری وجود ندارد" description="سرور هیچ حساب کاربری گزارش نمی‌کند." />
      ) : admins.length === 0 ? (
        <EmptyState title="مدیری یافت نشد" description="هیچ حسابی با نقش مدیر سیستم در فهرست کاربران نیست." />
      ) : (
        <Card className="rounded-2xl">
          <CardHeader>
            <CardTitle>حساب‌های مدیر</CardTitle>
            <CardDescription>
              {formatNumber(admins.length)} مدیر از {formatNumber(users.data?.length ?? 0)} حساب کاربری.
            </CardDescription>
          </CardHeader>
          <CardContent className="space-y-3">
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>نام نمایشی</TableHead>
                  <TableHead>شناسه</TableHead>
                  <TableHead>نقش</TableHead>
                  <TableHead>وضعیت</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {admins.map((u) => (
                  <TableRow key={u.id}>
                    <TableCell className="font-medium">{u.display_name}</TableCell>
                    <TableCell>
                      <TruncatedId id={u.id} />
                    </TableCell>
                    <TableCell>
                      <Badge>{roleFa(u.role)}</Badge>
                    </TableCell>
                    <TableCell>
                      {u.disabled ? (
                        <Badge variant="destructive">{statusFa(true)}</Badge>
                      ) : (
                        <Badge variant="success">{statusFa(false)}</Badge>
                      )}
                    </TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
            <p className="text-sm text-muted-foreground">
              برای ارتقا یا کاهش دسترسی هر حساب به{" "}
              <Link to="/admin-roles" className="text-primary hover:underline">
                نقش‌های مدیر
              </Link>{" "}
              بروید.
            </p>
          </CardContent>
        </Card>
      )}
    </div>
  );
}
