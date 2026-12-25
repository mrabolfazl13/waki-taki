import { useEffect, useState, type FormEvent } from "react";
import { useParams, Link } from "react-router-dom";
import { z } from "zod";
import { api, ApiError, storeTokens } from "../lib/api";
import { tokenPairSchema } from "../lib/schemas";
import { Badge } from "../components/ui/badge";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "../components/ui/card";
import { Input, Label } from "../components/ui/input";

const previewSchema = z.object({
  valid: z.boolean(),
  channel_id: z.string().nullable().optional(),
  channel_name: z.string().nullable().optional(),
  reason: z.string().nullable().optional(),
});

type Preview = z.infer<typeof previewSchema>;
type Stage = "loading" | "preview" | "joining" | "joined" | "error";

const qrPayloadToCode = (payload: string | undefined): string => {
  if (!payload) return "";
  try {
    const decoded = atob(payload.replace(/-/g, "+").replace(/_/g, "/"));
    const m = decoded.match(/[?&]c=([^&]+)/);
    return m && m[1] ? decodeURIComponent(m[1]) : payload;
  } catch {
    return payload;
  }
};

const REASON_FA: Record<string, string> = {
  channel_full: "ظرفیت این گفتگو تکمیل شده است.",
  invite_expired: "مدت اعتبار این دعوت به پایان رسیده است.",
  invite_used: "این دعوت قبلاً استفاده شده است.",
  invite_invalid: "این لینک دعوت نامعتبر است.",
  channel_disabled: "این گفتگو در حال حاضر غیرفعال است.",
};

export default function JoinPage() {
  const { code: rawCode } = useParams<{ code: string }>();
  const code = rawCode
    ? rawCode.startsWith("c2VjdXJldGFsaw")
      ? qrPayloadToCode(rawCode)
      : rawCode
    : "";
  const [stage, setStage] = useState<Stage>("loading");
  const [preview, setPreview] = useState<Preview | null>(null);
  const [displayName, setDisplayName] = useState("");
  const [password, setPassword] = useState("");
  const [message, setMessage] = useState("");
  const [appLink, setAppLink] = useState("");

  useEffect(() => {
    if (!code) {
      setStage("error");
      setMessage("لینک دعوت نامعتبر است.");
      return;
    }
    let cancelled = false;
    (async () => {
      try {
        const p = await api(
          `/invites/${encodeURIComponent(code)}/preview`,
          previewSchema,
          { noAuth: true },
        );
        if (cancelled) return;
        setPreview(p);
        setAppLink(`securetalk://join?c=${encodeURIComponent(code)}`);
        if (!p.valid) {
          setStage("error");
          setMessage(
            (p.reason && REASON_FA[p.reason]) ||
              "این لینک دعوت نامعتبر است یا منقضی شده.",
          );
        } else {
          setStage("preview");
        }
      } catch (e) {
        if (cancelled) return;
        setStage("error");
        setMessage(e instanceof ApiError ? e.message : "دریافت اطلاعات دعوت ناموفق بود.");
      }
    })();
    return () => {
      cancelled = true;
    };
  }, [code]);

  async function authenticate(mode: "login" | "register") {
    setStage("joining");
    setMessage("");
    try {
      if (mode === "register") {
        const pair = await api("/auth/register", tokenPairSchema, {
          method: "POST",
          body: { display_name: displayName, password: password || undefined },
          noAuth: true,
        });
        storeTokens(pair.access_token, pair.refresh_token);
      } else {
        const pair = await api("/auth/login", tokenPairSchema, {
          method: "POST",
          body: { display_name: displayName, password },
          noAuth: true,
        });
        storeTokens(pair.access_token, pair.refresh_token);
      }
      await join();
    } catch (e) {
      const detail = e instanceof ApiError ? e.message : "خطای نامشخص";
      setStage("preview");
      setMessage(
        detail === "invite_required"
          ? "ثبت‌نام فقط با کد دعوت مدیر ممکن است؛ از مدیر بخواهید برای شما کد ثبت‌نام بسازد."
          : detail,
      );
    }
  }

  async function join() {
    if (!preview?.channel_id) return;
    setStage("joining");
    try {
      await api(
        `/channels/${preview.channel_id}/join`,
        z.unknown(),
        { method: "POST", body: { invite_code: code } },
      );
      setStage("joined");
    } catch (e) {
      setStage("error");
      setMessage(e instanceof ApiError ? e.message : "عضویت در گفتگو ناموفق بود.");
    }
  }

  function handleSubmit(e: FormEvent) {
    e.preventDefault();
    void authenticate("login");
  }

  return (
    <div className="flex min-h-screen items-center justify-center bg-background p-4">
      <Card className="w-full max-w-md rounded-2xl shadow-lg">
        {stage === "loading" && (
          <CardContent className="py-10 text-center">
            <p className="text-sm text-muted-foreground">در حال بررسی لینک دعوت…</p>
          </CardContent>
        )}

        {stage === "joining" && (
          <CardContent className="py-10 text-center">
            <p className="text-sm text-muted-foreground">در حال عضویت در گفتگو…</p>
          </CardContent>
        )}

        {stage === "error" && (
          <>
            <CardHeader>
              <CardTitle className="text-lg">دعوت به گفتگوی خصوصی</CardTitle>
            </CardHeader>
            <CardContent className="space-y-3">
              <p className="text-sm text-destructive" role="alert">{message}</p>
              <p className="text-xs text-muted-foreground">
                اگر فکر می‌کنید این اشتباه است، از فرستنده بخواهید لینک تازه‌ای بفرستد.
              </p>
              <Link to="/login" className="text-sm text-primary hover:underline">
                ورود به کنسول مدیریت
              </Link>
            </CardContent>
          </>
        )}

        {stage === "joined" && (
          <>
            <CardHeader className="items-center text-center">
              <Badge variant="success" className="mb-1">عضویت انجام شد ✓</Badge>
              <CardTitle className="text-lg">عضو گفتگو شدید</CardTitle>
              <CardDescription>
                «{preview?.channel_name ?? "گفتگوی خصوصی"}» اکنون در فهرست گفتگوهای شماست.
              </CardDescription>
            </CardHeader>
            <CardContent className="space-y-3">
              <p className="text-xs text-muted-foreground">
                اپلیکیشن اندروید را باز کنید یا روی دستگاه جدید با همان نام نمایشی وارد شوید.
              </p>
              {appLink && (
                <a
                  href={appLink}
                  className="inline-flex h-10 w-full items-center justify-center rounded-md bg-primary px-4 text-sm font-medium text-primary-foreground transition-colors hover:bg-primary/90"
                >
                  باز کردن در اپلیکیشن
                </a>
              )}
              <Link to="/" className="block text-center text-xs text-muted-foreground hover:text-foreground">
                بازگشت
              </Link>
            </CardContent>
          </>
        )}

        {(stage === "preview") && (
          <>
            <CardHeader className="items-center text-center">
              <span className="mb-1 grid size-12 place-items-center rounded-2xl bg-primary text-xl font-extrabold text-primary-foreground shadow" aria-hidden="true">
                و
              </span>
              <CardTitle className="text-lg">دعوت به گفتگوی خصوصی</CardTitle>
              <CardDescription>
                {preview?.channel_name ? `«${preview.channel_name}»` : "گفتگوی خصوصی واکیتاکی"}
              </CardDescription>
            </CardHeader>
            <CardContent className="space-y-3">
              {message && (
                <p className="rounded-lg border border-destructive/30 bg-destructive/5 p-2.5 text-xs text-destructive" role="alert">
                  {message}
                </p>
              )}
              <form onSubmit={handleSubmit} className="space-y-3" noValidate>
                <div className="space-y-1.5">
                  <Label htmlFor="join-display-name">نام نمایشی</Label>
                  <Input
                    id="join-display-name"
                    value={displayName}
                    onChange={(e) => setDisplayName(e.target.value)}
                    required
                    autoComplete="username"
                  />
                </div>
                <div className="space-y-1.5">
                  <Label htmlFor="join-password">رمز عبور (در ثبت‌نام اختیاری)</Label>
                  <Input
                    id="join-password"
                    type="password"
                    dir="ltr"
                    className="text-left"
                    value={password}
                    onChange={(e) => setPassword(e.target.value)}
                    autoComplete="current-password"
                  />
                </div>
                <Button type="submit" className="w-full" disabled={!displayName.trim()}>
                  ورود و عضویت
                </Button>
              </form>
              <Button
                variant="outline"
                className="w-full"
                onClick={() => void authenticate("register")}
                disabled={!displayName.trim()}
              >
                ساخت حساب جدید و عضویت
              </Button>
              <p className="text-xs text-muted-foreground">
                با باز کردن این لینک فقط اعتبار دعوت بررسی می‌شود؛ احراز هویت و مجوز عضویت همچنان در سمت سرور
                اعمال می‌شود.
              </p>
              {appLink && (
                <a href={appLink} className="block text-xs text-primary hover:underline" dir="ltr">
                  باز کردن در اپلیکیشن اندروید (securetalk://)
                </a>
              )}
            </CardContent>
          </>
        )}
      </Card>
    </div>
  );
}
