import { useState } from "react";
import { useMutation, useQueryClient } from "@tanstack/react-query";
import { z } from "zod";
import { api, ApiError } from "../lib/api";
import { useAdminList } from "../lib/queries";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "../components/ui/card";
import { Badge } from "../components/ui/badge";
import { EmptyState, ErrorState, LoadingState } from "../components/ui/states";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "../components/ui/table";
import { PageHeader } from "../components/ui/page-header";

const inviteSchema = z.object({
  id: z.string(),
  created_by: z.string(),
  created_at: z.string(),
  expires_at: z.string(),
  used_by: z.string().nullable().optional(),
  used_at: z.string().nullable().optional(),
  used_count: z.number().optional(),
  max_uses: z.number().optional(),
});
type Invite = z.infer<typeof inviteSchema>;

const mintSchema = inviteSchema.extend({ code: z.string() });

const QUOTAS = [1, 10, 50, 100];

function statusOf(i: Invite): { label: string; variant: "default" | "secondary" | "destructive" | "success" } {
  const used = i.used_count ?? (i.used_by ? 1 : 0);
  const max = i.max_uses ?? 1;
  if (used >= max) return { label: "تمام‌شده", variant: "secondary" };
  if (new Date(i.expires_at).getTime() < Date.now()) return { label: "منقضی", variant: "destructive" };
  if (used > 0) return { label: "در حال استفاده", variant: "default" };
  return { label: "فعال", variant: "success" };
}

/** Signup invite codes: single-use or shared with several people (max_uses). */
export default function InvitesPage() {
  const invites = useAdminList<Invite>("signup-invites", "/admin/invites", inviteSchema);
  const queryClient = useQueryClient();
  const [quota, setQuota] = useState(1);
  const [minted, setMinted] = useState<{ code: string; maxUses: number } | null>(null);
  const [copied, setCopied] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const mint = useMutation({
    mutationFn: async () =>
      api("/admin/invites", mintSchema, { method: "POST", body: { ttl_hours: 72, max_uses: quota } }),
    onSuccess: (created) => {
      setMinted({ code: created.code ?? "", maxUses: created.max_uses ?? 1 });
      setCopied(false);
      setError(null);
      void queryClient.invalidateQueries({ queryKey: ["admin", "signup-invites"] });
    },
    onError: (e) => setError(e instanceof ApiError ? e.message : String(e)),
  });

  const revoke = useMutation({
    mutationFn: async (id: string) => api(`/admin/invites/${id}`, z.any(), { method: "DELETE" }),
    onSuccess: () => void queryClient.invalidateQueries({ queryKey: ["admin", "signup-invites"] }),
    onError: (e) => setError(e instanceof ApiError ? e.message : String(e)),
  });

  const joinUrl = minted ? `${window.location.origin}/join/${encodeURIComponent(minted.code)}` : null;

  const copy = async (text: string) => {
    await navigator.clipboard.writeText(text);
    setCopied(true);
    setTimeout(() => setCopied(false), 2000);
  };

  return (
    <div className="space-y-6">
      <PageHeader
        eyebrow="امنیت و دعوت"
        title="دعوت‌نامه‌های ثبت‌نام"
        description="کد دعوت برای ساخت حساب جدید. هر کد را می‌توان به یک نفر یا به چند نفر (تا سهمیه انتخابی) داد."
      />

      <Card className="rounded-2xl">
        <CardHeader>
          <CardTitle>ساخت کد دعوت</CardTitle>
          <CardDescription>
            کد اصلی فقط یک‌بار نمایش داده می‌شود — همین حالا آن را کپی کنید.
          </CardDescription>
        </CardHeader>
        <CardContent className="space-y-4">
          <div>
            <p className="mb-2 text-sm font-medium">این کد برای چند نفر قابل استفاده باشد؟</p>
            <div className="flex flex-wrap gap-2" role="group" aria-label="سهمیه استفاده">
              {QUOTAS.map((n) => (
                <button
                  key={n}
                  type="button"
                  onClick={() => setQuota(n)}
                  aria-pressed={quota === n}
                  className={`rounded-full border px-4 py-1.5 text-sm transition-colors ${
                    quota === n
                      ? "border-primary bg-primary/10 font-semibold text-primary"
                      : "border-border text-muted-foreground hover:bg-muted"
                  }`}
                >
                  {n === 1 ? "یک نفر" : `${n.toLocaleString("fa-IR")} نفر`}
                </button>
              ))}
            </div>
            {quota > 1 && (
              <p className="mt-2 text-xs text-muted-foreground">
                همین یک کد را برای {quota.toLocaleString("fa-IR")} نفر بفرستید؛ هر نفر می‌تواند یک بار با آن ثبت‌نام کند.
              </p>
            )}
          </div>

          <div className="flex flex-wrap gap-2">
            <Button onClick={() => mint.mutate()} disabled={mint.isPending}>
              {mint.isPending ? "در حال ساخت…" : "ساخت کد دعوت"}
            </Button>
          </div>

          {minted && (
            <div className="space-y-3 rounded-xl border border-primary/30 bg-primary/5 p-4">
              <div className="flex flex-wrap items-center gap-3">
                <code className="rounded-lg bg-card px-3 py-1.5 font-mono text-lg font-bold tracking-widest" dir="ltr">
                  {minted.code}
                </code>
                <Button variant="outline" size="sm" onClick={() => void copy(minted.code)}>
                  {copied ? "کپی شد ✓" : "کپی کد"}
                </Button>
                {minted.maxUses > 1 && (
                  <Badge variant="default">
                    سهمیه: {minted.maxUses.toLocaleString("fa-IR")} نفر
                  </Badge>
                )}
              </div>
              {joinUrl && (
                <div className="flex flex-wrap items-center gap-3 text-sm">
                  <span className="text-muted-foreground">لینک دعوت:</span>
                  <code className="max-w-full truncate rounded bg-card px-2 py-1 font-mono text-xs" dir="ltr">
                    {joinUrl}
                  </code>
                  <Button variant="outline" size="sm" onClick={() => void copy(joinUrl)}>
                    کپی لینک
                  </Button>
                </div>
              )}
            </div>
          )}

          {error && <p className="text-sm text-destructive">{error}</p>}
        </CardContent>
      </Card>

      {invites.isPending ? (
        <LoadingState />
      ) : invites.isError ? (
        <ErrorState message={invites.error.message} onRetry={() => invites.refetch()} />
      ) : (invites.data?.length ?? 0) === 0 ? (
        <EmptyState
          title="هنوز دعوت‌نامه‌ای نیست"
          description="با دکمه بالا یک کد بسازید و به فرد یا افراد موردنظر بدهید."
        />
      ) : (
        <Card className="rounded-2xl">
          <CardHeader>
            <CardTitle>تاریخچه دعوت‌نامه‌ها</CardTitle>
            <CardDescription>{(invites.data?.length ?? 0).toLocaleString("fa-IR")} کد</CardDescription>
          </CardHeader>
          <CardContent>
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>وضعیت</TableHead>
                  <TableHead>استفاده</TableHead>
                  <TableHead>ساخت</TableHead>
                  <TableHead>انقضا</TableHead>
                  <TableHead />
                </TableRow>
              </TableHeader>
              <TableBody>
                {invites.data?.map((i) => {
                  const st = statusOf(i);
                  const used = i.used_count ?? (i.used_by ? 1 : 0);
                  const max = i.max_uses ?? 1;
                  return (
                    <TableRow key={i.id}>
                      <TableCell>
                        <Badge variant={st.variant}>{st.label}</Badge>
                      </TableCell>
                      <TableCell>
                        <span className="inline-flex items-center gap-2">
                          <span className="tabular-nums">
                            {used.toLocaleString("fa-IR")} از {max.toLocaleString("fa-IR")}
                          </span>
                          <span className="h-1.5 w-16 overflow-hidden rounded-full bg-muted">
                            <span
                              className="block h-full rounded-full bg-primary"
                              style={{ width: `${Math.min(100, (used / max) * 100)}%` }}
                            />
                          </span>
                        </span>
                      </TableCell>
                      <TableCell>{new Date(i.created_at).toLocaleString("fa-IR")}</TableCell>
                      <TableCell>{new Date(i.expires_at).toLocaleString("fa-IR")}</TableCell>
                      <TableCell className="text-end">
                        {used < max && (
                          <Button variant="outline" size="sm" onClick={() => revoke.mutate(i.id)} disabled={revoke.isPending}>
                            لغو
                          </Button>
                        )}
                      </TableCell>
                    </TableRow>
                  );
                })}
              </TableBody>
            </Table>
          </CardContent>
        </Card>
      )}
    </div>
  );
}
