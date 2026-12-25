import { clsx, type ClassValue } from "clsx";
import { twMerge } from "tailwind-merge";

export function cn(...inputs: ClassValue[]) {
  return twMerge(clsx(inputs));
}

export function formatNumber(value: number): string {
  return value.toLocaleString("fa-IR");
}

/** Persian date + time in the user's locale calendar (fa-IR). */
export function formatDateTime(iso: string): string {
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  return d.toLocaleString("fa-IR", {
    year: "numeric",
    month: "short",
    day: "2-digit",
    hour: "2-digit",
    minute: "2-digit",
    second: "2-digit",
  });
}

export function formatDate(iso?: string | null): string {
  if (!iso) return "—";
  const d = new Date(iso);
  if (Number.isNaN(d.getTime())) return iso;
  return d.toLocaleDateString("fa-IR");
}

/** Human-readable remaining time for floor leases (ms → Persian seconds). */
export function formatRemainingMs(ms: number): string {
  if (ms <= 0) return "منقضی";
  const seconds = Math.ceil(ms / 1000);
  return `${formatNumber(seconds)} ثانیه`;
}

/** Pretty-print JSON details for event/audit tables; never hides raw data. */
export function formatDetail(detail: unknown): string {
  if (detail === undefined || detail === null) return "—";
  if (typeof detail === "string") return detail;
  if (typeof detail === "object" && Object.keys(detail as Record<string, unknown>).length === 0) {
    return "—";
  }
  try {
    return JSON.stringify(detail, null, 2);
  } catch {
    return String(detail);
  }
}
