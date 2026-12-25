import { Button } from "./button";

export function Skeleton({ className }: { className?: string }) {
  return <div className={`animate-pulse rounded-xl bg-muted ${className ?? ""}`} aria-hidden="true" />;
}

export function LoadingState({ label = "در حال بارگذاری…" }: { label?: string }) {
  return (
    <div className="flex flex-col items-center justify-center gap-4 rounded-2xl border border-dashed border-border/80 bg-card/40 py-14" role="status" aria-live="polite">
      <span className="relative grid size-10 place-items-center">
        <span className="absolute inset-0 animate-spin rounded-full border-2 border-primary/20 border-t-primary" />
        <span className="size-2.5 rounded-full bg-primary/70" />
      </span>
      <div className="w-full max-w-xs space-y-2">
        <Skeleton className="mx-auto h-3 w-40" />
        <Skeleton className="mx-auto h-3 w-24" />
      </div>
      <span className="text-sm text-muted-foreground">{label}</span>
    </div>
  );
}

export function EmptyState({ title, description }: { title: string; description?: string }) {
  return (
    <div className="flex flex-col items-center justify-center gap-2 rounded-2xl border border-dashed border-border/80 bg-card/40 px-6 py-14 text-center">
      <span className="grid size-11 place-items-center rounded-2xl bg-muted text-muted-foreground">
        <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" aria-hidden="true">
          <path d="M4 7.5A2.5 2.5 0 0 1 6.5 5h11A2.5 2.5 0 0 1 20 7.5v9a2.5 2.5 0 0 1-2.5 2.5h-11A2.5 2.5 0 0 1 4 16.5v-9Z" />
          <path d="M8 10h8M8 14h5" strokeLinecap="round" />
        </svg>
      </span>
      <p className="font-semibold">{title}</p>
      {description && <p className="max-w-md text-sm text-muted-foreground">{description}</p>}
    </div>
  );
}

/** Server could not provide data (error / 404 / schema mismatch). Distinct from "0 rows". */
export function UnavailableState({ title = "داده در دسترس نیست", reason }: { title?: string; reason?: string }) {
  return (
    <div
      className="flex flex-col items-center justify-center gap-2 rounded-2xl border border-warning/30 bg-warning/[0.06] px-6 py-12 text-center"
      role="alert"
    >
      <span className="grid size-11 place-items-center rounded-2xl bg-warning/10 text-warning">
        <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" aria-hidden="true">
          <path d="M10.29 3.86L1.82 18a2 2 0 0 0 1.71 3h16.94a2 2 0 0 0 1.71-3L13.71 3.86a2 2 0 0 0-3.42 0z" />
          <line x1="12" y1="9" x2="12" y2="13" />
          <line x1="12" y1="17" x2="12.01" y2="17" />
        </svg>
      </span>
      <p className="font-semibold text-warning">{title}</p>
      <p className="max-w-md text-sm text-muted-foreground">
        {reason ?? "سرور برای این نما دادهٔ قابل استفاده‌ای برنگرداند؛ به‌جای نمایش صفر گمراه‌کننده، مقداری نمایش داده نمی‌شود."}
      </p>
    </div>
  );
}

export function ErrorState({ message, onRetry }: { message: string; onRetry?: () => void }) {
  return (
    <div className="flex flex-col items-center justify-center gap-3 rounded-2xl border border-destructive/25 bg-destructive/[0.045] px-6 py-12 text-center" role="alert">
      <span className="grid size-11 place-items-center rounded-2xl bg-destructive/10 text-destructive">
        <svg width="22" height="22" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.8" aria-hidden="true">
          <circle cx="12" cy="12" r="9" />
          <path d="M12 8v5M12 16.5v.01" strokeLinecap="round" />
        </svg>
      </span>
      <p className="font-semibold text-destructive">خطایی رخ داد</p>
      <p className="max-w-md text-sm text-muted-foreground" dir="auto">{message}</p>
      {onRetry && (
        <Button variant="outline" size="sm" onClick={onRetry}>
          تلاش دوباره
        </Button>
      )}
    </div>
  );
}
