import { useMemo, useState } from "react";
import { useAdminConfig } from "../lib/queries";
import { ApiError } from "../lib/api";
import { Badge } from "../components/ui/badge";
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from "../components/ui/card";
import { Input } from "../components/ui/input";
import { ErrorState, LoadingState, UnavailableState } from "../components/ui/states";
import {
  CONFIG_GROUP_LABELS,
  CONFIG_GROUP_ORDER,
  boolFa,
  configFieldMeta,
  type ConfigFieldMeta,
} from "../lib/labels";
import { formatNumber } from "../lib/utils";

type ConfigValue = string | number | boolean | null;

function renderValue(value: ConfigValue) {
  if (value === null) return <span className="text-xs text-warning">بدون مقدار</span>;
  if (typeof value === "boolean") {
    return value ? <Badge variant="success">{boolFa(value)}</Badge> : <Badge variant="secondary">{boolFa(value)}</Badge>;
  }
  if (typeof value === "number") {
    return <span className="font-semibold tabular-nums">{formatNumber(value)}</span>;
  }
  return <span className="tabular-nums">{value}</span>;
}

/**
 * Configuration is displayed only from the backend's GET /admin/config
 * endpoint. Secrets are never displayed - the backend is responsible for
 * redaction (it returns non-sensitive operational values only).
 */
export default function ConfigurationPage() {
  const config = useAdminConfig();
  const [search, setSearch] = useState("");

  const grouped = useMemo(() => {
    const entries = config.data ? Object.entries(config.data) : [];
    const q = search.trim().toLowerCase();
    const map = new Map<ConfigFieldMeta["group"], [string, ConfigValue][]>();
    for (const [key, value] of entries) {
      const meta = configFieldMeta(key);
      if (q && !`${key} ${meta.label} ${meta.hint}`.toLowerCase().includes(q)) continue;
      const list = map.get(meta.group) ?? [];
      list.push([key, value]);
      map.set(meta.group, list);
    }
    return { map, total: entries.length, shown: Array.from(map.values()).flat().length };
  }, [config.data, search]);

  return (
    <div className="space-y-4">
      <div className="flex flex-wrap items-end justify-between gap-3">
        <div>
          <h1 className="text-2xl font-semibold">پیکربندی</h1>
          <p className="text-sm text-muted-foreground">
            مقادیر عملیاتی گزارش‌شده توسط سرور (GET /admin/config)، شامل محدودیت‌های نرخ WebSocket فاز ۴؛
            مقادیر حساس هرگز نمایش داده نمی‌شوند و پنهان‌سازی بر عهدهٔ بک‌اند است.
          </p>
        </div>
        {config.isSuccess && (
          <Input
            type="search"
            aria-label="جست‌وجوی کلیدهای پیکربندی"
            placeholder="جست‌وجو در نام یا توضیح کلید…"
            value={search}
            onChange={(e) => setSearch(e.target.value)}
            className="max-w-xs"
          />
        )}
      </div>

      {config.isPending ? (
        <LoadingState />
      ) : config.isError ? (
        config.error instanceof ApiError && config.error.status === 404 ? (
          <UnavailableState
            title="نقطهٔ پایانی پیکربندی در دسترس نیست"
            reason="بک‌اند فعلاً GET /admin/config را ارائه نمی‌دهد؛ هیچ مقدار حدسی نمایش داده نمی‌شود."
          />
        ) : (
          <ErrorState message={config.error.message} onRetry={() => config.refetch()} />
        )
      ) : (config.data ? Object.keys(config.data).length : 0) === 0 ? (
        <UnavailableState title="پیکربندی گزارش نشد" reason="پاسخ GET /admin/config هیچ کلیدی برنگرداند." />
      ) : grouped.shown === 0 ? (
        <UnavailableState
          title="کلیدی با این جست‌وجو یافت نشد"
          reason={`از میان ${formatNumber(grouped.total)} کلید گزارش‌شده، هیچ کلیدی با عبارت جست‌وجو مطابقت ندارد.`}
        />
      ) : (
        <div className="space-y-4">
          {CONFIG_GROUP_ORDER.map((group) => {
            const items = grouped.map.get(group);
            if (!items || items.length === 0) return null;
            return (
              <Card key={group} className="rounded-2xl">
                <CardHeader>
                  <CardTitle>{CONFIG_GROUP_LABELS[group]}</CardTitle>
                  <CardDescription>{formatNumber(items.length)} کلید در این دسته.</CardDescription>
                </CardHeader>
                <CardContent>
                  <dl className="divide-y divide-border">
                    {items.map(([key, value]) => {
                      const meta = configFieldMeta(key);
                      return (
                        <div key={key} className="grid gap-1 py-3 sm:grid-cols-[minmax(0,1.5fr)_minmax(0,1fr)] sm:items-center sm:gap-4">
                          <div>
                            <dt className="font-medium">{meta.label}</dt>
                            <dd className="mt-0.5 text-xs text-muted-foreground">{meta.hint}</dd>
                            <dd className="mt-0.5 font-mono text-[11px] text-muted-foreground/80" dir="ltr">
                              {key}
                            </dd>
                          </div>
                          <dd className="sm:text-end">{renderValue(value)}</dd>
                        </div>
                      );
                    })}
                  </dl>
                </CardContent>
              </Card>
            );
          })}
        </div>
      )}
    </div>
  );
}
