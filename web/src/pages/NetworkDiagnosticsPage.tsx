import { useState } from "react";
import { useQuery } from "@tanstack/react-query";
import { z } from "zod";
import { api, apiPublic } from "../lib/api";
import { Badge } from "../components/ui/badge";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "../components/ui/card";
import { ErrorState, LoadingState } from "../components/ui/states";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "../components/ui/table";

const livenessSchema = z.object({}).passthrough();

interface ProbeResult {
  path: string;
  latencyMs: number;
  ok: boolean;
  httpStatus: number | null;
}

/** Measures real HTTP round-trip time from the browser to the backend. */
async function probe(path: string, isPublic = false): Promise<ProbeResult> {
  const start = performance.now();
  try {
    // /health lives at the root, not under /api/v1.
    if (isPublic) await apiPublic(path, livenessSchema);
    else await api(path, livenessSchema);
    return { path, latencyMs: Math.round(performance.now() - start), ok: true, httpStatus: 200 };
  } catch (err) {
    const status = err && typeof err === "object" && "status" in err ? (err as { status: number }).status : null;
    return { path, latencyMs: Math.round(performance.now() - start), ok: false, httpStatus: status };
  }
}

const PROBE_PATHS = ["/health", "/admin/health", "/admin/realtime", "/admin/users"];

export default function NetworkDiagnosticsPage() {
  const [probes, setProbes] = useState<ProbeResult[] | null>(null);
  const [busy, setBusy] = useState(false);

  // Background reachability of the public liveness endpoint.
  const liveness = useQuery({
    queryKey: ["diagnostics", "health-probe"],
    queryFn: () => apiPublic("/health", livenessSchema),
    retry: false,
    refetchInterval: 30000,
  });

  const runProbes = async () => {
    setBusy(true);
    try {
      const results: ProbeResult[] = [];
      for (const path of PROBE_PATHS) {
        results.push(await probe(path, path === "/health"));
      }
      setProbes(results);
    } finally {
      setBusy(false);
    }
  };

  const backendReachable = liveness.isSuccess;

  return (
    <div className="space-y-4">
      <div>
        <h1 className="text-2xl font-semibold">عیب‌یابی شبکه</h1>
        <p className="text-sm text-muted-foreground">
          اندازه‌گیری واقعی رفت‌وبرگشت از همین مرورگر تا API بک‌اند؛ هیچ مقدار ساختگی یا کش‌شده‌ای نمایش داده
          نمی‌شود.
        </p>
      </div>

      <Card className="rounded-2xl">
        <CardHeader>
          <CardTitle>دسترس‌پذیری سرور</CardTitle>
          <CardDescription>پایش پیوستهٔ GET /health (هر ۳۰ ثانیه)</CardDescription>
        </CardHeader>
        <CardContent>
          {liveness.isPending ? (
            <LoadingState />
          ) : liveness.isError ? (
            <ErrorState message={`سرور در دسترس نیست: ${liveness.error.message}`} onRetry={() => liveness.refetch()} />
          ) : (
            <div className="flex items-center gap-3">
              <Badge variant="success">در دسترس</Badge>
              <span className="text-sm text-muted-foreground">پاسخ GET /health با موفقیت دریافت شد.</span>
            </div>
          )}
        </CardContent>
      </Card>

      <Card className="rounded-2xl">
        <CardHeader className="flex-row flex-wrap items-center justify-between gap-3 space-y-0">
          <div>
            <CardTitle>سنجش تأخیر</CardTitle>
            <CardDescription>یک درخواست واقعی برای هر نقطهٔ پایانی؛ بدون دادهٔ ساختگی.</CardDescription>
          </div>
          <Button onClick={runProbes} disabled={busy}>
            {busy ? "در حال سنجش…" : "اجرای سنجش"}
          </Button>
        </CardHeader>
        <CardContent>
          {!probes ? (
            <p className="py-6 text-center text-sm text-muted-foreground">
              هنوز سنجشی انجام نشده است؛ برای اندازه‌گیری دکمهٔ «اجرای سنجش» را بزنید.
            </p>
          ) : (
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>نقطهٔ پایانی</TableHead>
                  <TableHead>نتیجه</TableHead>
                  <TableHead>وضعیت HTTP</TableHead>
                  <TableHead>رفت‌وبرگشت</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {probes.map((p) => (
                  <TableRow key={p.path}>
                    <TableCell className="font-mono text-xs" dir="ltr">{p.path}</TableCell>
                    <TableCell>
                      {p.ok ? <Badge variant="success">موفق</Badge> : <Badge variant="destructive">ناموفق</Badge>}
                    </TableCell>
                    <TableCell className="tabular-nums">
                      {p.httpStatus === null ? "—" : p.httpStatus.toLocaleString("fa-IR")}
                    </TableCell>
                    <TableCell className="tabular-nums">
                      {p.latencyMs.toLocaleString("fa-IR")} میلی‌ثانیه
                    </TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          )}
          {!backendReachable && !liveness.isPending && (
            <p className="mt-3 text-sm text-warning" role="status">
              توجه: سرور در حال حاضر در دسترس نیست؛ ممکن است نتیجهٔ همهٔ سنجش‌ها ناموفق باشد.
            </p>
          )}
        </CardContent>
      </Card>
    </div>
  );
}
