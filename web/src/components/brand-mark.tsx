import { cn } from "../lib/utils";

/** WakiTaki waveform brand mark (RTL-aware, pure CSS/SVG, no external assets). */
export function BrandMark({ size = "md", className }: { size?: "sm" | "md" | "lg"; className?: string }) {
  const box = size === "sm" ? "size-9 rounded-xl" : size === "lg" ? "size-14 rounded-2xl" : "size-10 rounded-2xl";
  return (
    <span
      className={cn(
        "relative grid shrink-0 place-items-center overflow-hidden bg-gradient-to-br from-[#0b2a25] via-[#0d3b33] to-[#0a1220] text-emerald-300 shadow-lg shadow-primary/20 ring-1 ring-emerald-300/20",
        box,
        className,
      )}
      aria-hidden="true"
    >
      <span className="pointer-events-none absolute inset-0 bg-[radial-gradient(circle_at_25%_15%,rgba(94,234,212,0.35),transparent_55%)]" />
      <span className="relative flex items-center gap-[2px]" style={{ height: size === "lg" ? 26 : 18 }}>
        {[0.45, 0.95, 0.65, 1, 0.55, 0.8].map((scale, index) => (
          <span
            key={index}
            className="w-[3px] rounded-full bg-gradient-to-t from-cyan-300 to-emerald-200"
            style={{
              height: `${Math.round((size === "lg" ? 26 : 18) * scale)}px`,
              animationDelay: `${index * 110}ms`,
            }}
          />
        ))}
      </span>
    </span>
  );
}
