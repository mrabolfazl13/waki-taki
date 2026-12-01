import { useState, type FormEvent } from "react";
import { Navigate, useNavigate } from "react-router-dom";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "../components/ui/card";
import { Input, Label } from "../components/ui/input";
import { useAuth } from "../lib/auth";
import { ApiError } from "../lib/api";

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
    <div className="relative flex min-h-screen items-center justify-center overflow-hidden bg-background p-4">
      {/* decorative glows */}
      <div
        aria-hidden="true"
        className="pointer-events-none absolute -top-32 end-[-10%] size-[420px] rounded-full bg-primary/10 blur-3xl"
      />
      <div
        aria-hidden="true"
        className="pointer-events-none absolute -bottom-32 start-[-10%] size-[420px] rounded-full bg-success/10 blur-3xl"
      />

      <Card className="w-full max-w-sm rounded-2xl shadow-lg">
        <CardHeader className="items-center text-center">
          <span
            className="mb-1 grid size-12 place-items-center rounded-2xl bg-primary text-xl font-extrabold text-primary-foreground shadow"
            aria-hidden="true"
          >
            و
          </span>
          <CardTitle className="text-lg">کنسول مدیریت واکیتاکی</CardTitle>
          <CardDescription>برای ورود، اطلاعات حساب مدیر را وارد کنید.</CardDescription>
        </CardHeader>
        <CardContent>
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
              />
            </div>
            {error && (
              <p className="text-sm text-destructive" role="alert">
                {error}
              </p>
            )}
            <Button type="submit" className="w-full" disabled={busy}>
              {busy ? "در حال ورود…" : "ورود"}
            </Button>
          </form>
          <p className="mt-4 text-center text-[11px] text-muted-foreground">
            دسترسی به این کنسول مخصوص مدیران سیستم است.
          </p>
        </CardContent>
      </Card>
    </div>
  );
}
