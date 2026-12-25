import type { HTMLAttributes } from "react";
import { severityFa } from "../../lib/labels";
import { cn } from "../../lib/utils";

type Variant = "default" | "secondary" | "destructive" | "warning" | "success" | "outline";

const variants: Record<Variant, string> = {
  default: "bg-primary/10 text-primary ring-1 ring-inset ring-primary/20",
  secondary: "bg-secondary text-secondary-foreground ring-1 ring-inset ring-border/70",
  destructive: "bg-destructive/10 text-destructive ring-1 ring-inset ring-destructive/20",
  warning: "bg-warning/10 text-warning ring-1 ring-inset ring-warning/20",
  success: "bg-success/10 text-success ring-1 ring-inset ring-success/20",
  outline: "border border-border text-muted-foreground",
};

export interface BadgeProps extends HTMLAttributes<HTMLSpanElement> {
  variant?: Variant;
}

export function Badge({ className, variant = "default", ...props }: BadgeProps) {
  return (
    <span
      className={cn(
        "inline-flex items-center rounded-full px-2.5 py-0.5 text-[11px] font-semibold whitespace-nowrap",
        variants[variant],
        className,
      )}
      {...props}
    />
  );
}

const severityVariant: Record<string, Variant> = {
  critical: "destructive",
  high: "destructive",
  medium: "warning",
  low: "secondary",
  info: "outline",
  warning: "warning",
};

export function SeverityBadge({ severity }: { severity: string }) {
  const s = severity.toLowerCase();
  return (
    <Badge variant={severityVariant[s] ?? "outline"} title={severity}>
      {severityFa(severity)}
    </Badge>
  );
}
