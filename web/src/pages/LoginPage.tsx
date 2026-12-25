import { useState, type FormEvent } from "react";
import { Navigate, useNavigate } from "react-router-dom";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "../components/ui/card";
import { Input, Label } from "../components/ui/input";
import { BrandMark } from "../components/brand-mark";
import { ThemeToggle } from "../components/layout";
import { useAuth } from "../lib/auth";
import { ApiError } from "../lib/api";

const FEATURES = [
  {
    title: "رمزنگاری سرتاسری",
    hint: "کلیدها و رسانهٔ صوتی هرگز به‌صورت متن ساده در سرور ذخیره نمی‌شوند.",
    icon: "⛨",
  },
  {
    title: "مدیریت کاربران و دستگاه‌ها",
    hint: "نقش‌ها، دستگاه‌های ثبت‌شده، کانال‌ها و دعوت‌نامه‌ها در یک نما.",
    icon: "◉",
  },
  {
    title: "پایش لحظه‌ای WebSocket و کف صحبت",
    hint: "اتصال‌های زنده، اجاره‌های کف و محدودیت‌های نرخ فاز ۴.",
    icon: "⇄",
  },
];

export default function LoginPage() {
  const { isAuthenticated, login } = useAuth();
  const navigate = useNavigate();
  const [displayName, setDisplayName] = useState("");
  const [password, setPassword] = useState("");
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  if (isAuthenticated) return <Navigate to="/" replace />;

  const handleSubmit = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    setBusy(true);
    try {
      await login(displayName, password);
      navigate("/", { replace: true });
    } catch (err) {
      setError(
        err instanceof ApiError
          ? err.message
          : "ارتباط با سرور احراز هویت برقرار نشد.",
      );
    } finally {
      setBusy(false);
    }
  };

  return (
    <div className="relative flex min-h-screen items-center justify-center overflow-hidden p-4 sm:p-8">
      <div aria-hidden="true" className="pointer-events-none absolute -top-40 end-[-8%] size-[480px] rounded-full bg-primary/15 blur-3xl" />
      <div aria-hidden="true" className="pointer-events-none absolute -bottom-40 start-[-8%] size-[480px] rounded-full bg-[var(--color-brand-2)]/15 blur-3xl" />

      <div className="relative grid w-full max-w-5xl overflow-hidden rounded-[2rem] border border-border/60 bg-card/80 shadow-[0_30px_90px_-40px_rgba(2,44,34,0.55)] backdrop-blur-xl md:grid-cols-[1.05fr_0.95fr]">
        {/* Brand / hero side */}
        <section className="relative hidden overflow-hidden bg-gradient-to-br from-[#071f1a] via-[#0b2f29] to-[#0a1626] p-8 text-emerald-50 md:flex md:flex-col md:justify-between lg:p-10">
          <div className="grid-texture absolute inset-0 opacity-25" aria-hidden="true" />
          <div className="pointer-events-none absolute -end-20 -top-20 size-72 rounded-full bg-emerald-400/20 blur-3xl" aria-hidden="true" />
          <div className="pointer-events-none absolute -bottom-24 -start-16 size-72 rounded-full bg-cyan-400/15 blur-3xl" aria-hidden="true" />

          <div className="relative space-y-8">
            <div className="flex items-center gap-3">
              <BrandMark size="lg" />
              <div>
                <p className="text-xl font-extrabold tracking-tight">واکیتاکی</p>
                <p className="text-xs text-emerald-100/70">کنسول مدیریت و عملیات</p>
              </div>
            </div>

            <div className="space-y-3">
              <span className="inline-flex items-center gap-2 rounded-full border border-emerald-300/20 bg-emerald-300/10 px-3 py-1 text-[11px] font-semibold text-emerald-200">
                <span className="size-1.5 rounded-full bg-emerald-300" aria-hidden="true" />
                نسخهٔ ۰.۱۷.۰ · پنل مدیریت
              </span>
              <h2 className="max-w-sm text-3xl font-extrabold leading-[1.6] tracking-tight">
                کنترل کامل گفتگوهای صوتی رمزنگاری‌شده، در یک نگاه.
              </h2>
              <p className="max-w-sm text-sm leading-7 text-emerald-100/70">
                نظارت بر کاربران، دستگاه‌ها، کانال‌ها، رویدادهای امنیتی و زیرساخت لحظه‌ای واکیتاکی؛ با رابط
                راست‌به‌چپ و فونت وزیرمتن.
              </p>
            </div>

            <ul className="space-y-3">
              {FEATURES.map((feature) => (
                <li key={feature.title} className="flex items-start gap-3 rounded-2xl border border-white/10 bg-white/[0.04] p-3.5 backdrop-blur-sm">
                  <span className="grid size-9 shrink-0 place-items-center rounded-xl bg-emerald-300/15 text-sm text-emerald-200" aria-hidden="true">
                    {feature.icon}
                  </span>
                  <div>
                    <p className="text-sm font-semibold">{feature.title}</p>
                    <p className="text-xs leading-6 text-emerald-100/60">{feature.hint}</p>
                  </div>
                </li>
              ))}
            </ul>
          </div>

          <div className="relative mt-10 flex items-center gap-2" aria-hidden="true">
            {[0.5, 0.9, 0.65, 1, 0.7, 0.45, 0.85, 0.6].map((h, i) => (
              <span
                key={i}
                className="wave-bar w-1.5 rounded-full bg-gradient-to-t from-emerald-300/80 to-cyan-200/80"
                style={{ height: `${Math.round(h * 42)}px`, animationDelay: `${i * 120}ms` }}
              />
            ))}
            <span className="ms-3 text-[11px] text-emerald-100/50">صدای سرتاسری رمزنگاری‌شده</span>
          </div>
        </section>

        {/* Form side */}
        <section className="relative flex flex-col justify-center p-6 sm:p-10">
          <div className="mb-6 flex items-center justify-between md:hidden">
            <div className="flex items-center gap-2">
              <BrandMark />
              <span className="text-base font-extrabold">واکیتاکی</span>
            </div>
            <ThemeToggle />
          </div>
          <div className="absolute end-4 top-4 hidden md:block">
            <ThemeToggle />
          </div>

          <Card className="border-none bg-transparent shadow-none backdrop-blur-none">
            <CardHeader className="p-0 pb-6">
              <CardTitle className="text-2xl font-extrabold">ورود به کنسول مدیریت</CardTitle>
              <CardDescription>
                برای ادامه، نام کاربری و رمز عبور حساب مدیر را وارد کنید.
              </CardDescription>
            </CardHeader>
            <CardContent className="p-0">
              <form onSubmit={handleSubmit} className="space-y-4" noValidate>
                <div className="space-y-1.5">
                  <Label htmlFor="display-name">نام کاربری</Label>
                  <Input
                    id="display-name"
                    name="display_name"
                    autoComplete="username"
                    required
                    dir="ltr"
                    className="text-left"
                    value={displayName}
                    onChange={(e) => setDisplayName(e.target.value)}
                    placeholder="admin"
                  />
                </div>
                <div className="space-y-1.5">
                  <Label htmlFor="password">رمز عبور</Label>
                  <Input
                    id="password"
                    name="password"
                    type="password"
                    autoComplete="current-password"
                    required
                    dir="ltr"
                    className="text-left"
                    value={password}
                    onChange={(e) => setPassword(e.target.value)}
                    placeholder="••••••••"
                  />
                </div>
                {error && (
                  <p className="rounded-xl border border-destructive/25 bg-destructive/[0.06] px-3 py-2.5 text-xs leading-6 text-destructive" role="alert">
                    {error}
                  </p>
                )}
                <Button type="submit" size="lg" className="w-full" disabled={busy}>
                  {busy ? "در حال ورود…" : "ورود به پنل"}
                </Button>
              </form>
              <p className="mt-5 flex items-center justify-center gap-2 text-center text-[11px] text-muted-foreground">
                <span aria-hidden="true">⛨</span>
                دسترسی به این کنسول مخصوص مدیران سیستم است.
              </p>
            </CardContent>
          </Card>
        </section>
      </div>
    </div>
  );
}
