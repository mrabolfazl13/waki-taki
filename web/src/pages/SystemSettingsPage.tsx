import { useState } from "react";
import { useAdminSettings, useUpdateAdminSettings } from "../lib/queries";
import { ApiError } from "../lib/api";
import type { AdminSettingsInput } from "../lib/schemas";
import { Button } from "../components/ui/button";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "../components/ui/card";
import { Badge } from "../components/ui/badge";
import { ErrorState, LoadingState, UnavailableState } from "../components/ui/states";
import { SETTING_META } from "../lib/labels";

const SETTING_KEYS = ["registration_enabled", "maintenance_mode", "invite_creation_enabled"] as const;

/** Operational toggles edited via PUT /admin/settings (admin-gated, audited). */
export default function SystemSettingsPage() {
  const settings = useAdminSettings();
  const update = useUpdateAdminSettings();
  const [draft, setDraft] = useState<AdminSettingsInput | null>(null);
  const [notice, setNotice] = useState<string | null>(null);

  if (settings.isPending) {
    return (
      <div className="space-y-4">
        <Header />
        <LoadingState />
      </div>
    );
  }

  if (settings.isError) {
    return (
      <div className="space-y-4">
        <Header />
        {settings.error instanceof ApiError && settings.error.status === 404 ? (
          <UnavailableState
            title="نقطهٔ پایانی تنظیمات در دسترس نیست"
            reason="بک‌اند فعلاً GET /admin/settings را ارائه نمی‌دهد؛ هیچ مقدار پیش‌فرض حدسی نمایش داده نمی‌شود."
          />
        ) : (
          <ErrorState message={settings.error.message} onRetry={() => settings.refetch()} />
        )}
      </div>
    );
  }

  const effective: AdminSettingsInput = draft ?? {
    registration_enabled: settings.data.registration_enabled,
    maintenance_mode: settings.data.maintenance_mode,
    invite_creation_enabled: settings.data.invite_creation_enabled,
  };

  const dirty = Object.entries(effective).some(
    ([k, v]) => v !== undefined && settings.data[k as keyof typeof settings.data] !== v,
  );

  const save = () => {
    const changed = Object.fromEntries(
      Object.entries(effective).filter(([k, v]) => v !== undefined && settings.data[k as keyof typeof settings.data] !== v),
    );
    setNotice(null);
    update.mutate(changed, {
      onSuccess: () => {
        setDraft(null);
        setNotice("تغییرات با موفقیت ذخیره شد ✓");
      },
    });
  };

  return (
    <div className="space-y-4">
      <Header />
      <Card className="rounded-2xl">
        <CardHeader>
          <CardTitle>کلیدهای عملیاتی</CardTitle>
          <CardDescription>
            مقادیر در سمت سرور ذخیره می‌شوند و هر تغییر در گزارش حسابرسی ثبت می‌شود.
            {update.isPending ? " در حال ذخیره…" : ""}
          </CardDescription>
        </CardHeader>
        <CardContent className="space-y-3">
          {update.isError && (
            <p className="text-sm text-destructive" role="alert">
              ذخیره ناموفق بود: {update.error.message}
            </p>
          )}
          {notice && (
            <p className="text-sm text-success" role="status">
              {notice}
            </p>
          )}
          <div className="divide-y divide-border rounded-xl border border-border">
            {SETTING_KEYS.map((key) => {
              const meta = SETTING_META[key] ?? { label: key, hint: "" };
              const checked = effective[key] ?? false;
              return (
                <div key={key} className="flex flex-wrap items-center justify-between gap-3 p-3">
                  <div className="min-w-0 flex-1">
                    <label htmlFor={`setting-${key}`} className="block text-sm font-medium">
                      {meta.label}
                    </label>
                    <p className="mt-0.5 text-xs text-muted-foreground">{meta.hint}</p>
                    <p className="mt-0.5 font-mono text-[11px] text-muted-foreground/80" dir="ltr">
                      {key}
                    </p>
                  </div>
                  <div className="flex items-center gap-2">
                    <Badge variant={checked ? "success" : "secondary"}>{checked ? "روشن" : "خاموش"}</Badge>
                    <input
                      id={`setting-${key}`}
                      type="checkbox"
                      className="size-4 accent-[var(--color-primary)]"
                      checked={checked}
                      onChange={(e) => {
                        setNotice(null);
                        setDraft({ ...effective, [key]: e.target.checked });
                      }}
                    />
                  </div>
                </div>
              );
            })}
          </div>
          <div className="flex flex-wrap items-center gap-2">
            <Button size="sm" disabled={!dirty || update.isPending} onClick={save}>
              {update.isPending ? "در حال ذخیره…" : "ذخیرهٔ تغییرات"}
            </Button>
            {dirty && (
              <Button size="sm" variant="ghost" disabled={update.isPending} onClick={() => setDraft(null)}>
                لغو تغییرات
              </Button>
            )}
            {dirty && <span className="text-xs text-muted-foreground">تغییرات ذخیره‌نشده دارید.</span>}
          </div>
        </CardContent>
      </Card>
    </div>
  );
}

function Header() {
  return (
    <div>
      <h1 className="text-2xl font-semibold">تنظیمات سیستم</h1>
      <p className="text-sm text-muted-foreground">
        کلیدهای عملیاتی سمت سرور از GET /admin/settings خوانده و با PUT /admin/settings ذخیره می‌شوند.
      </p>
    </div>
  );
}
