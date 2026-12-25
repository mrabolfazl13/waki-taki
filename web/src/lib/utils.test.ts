import { describe, expect, it } from "vitest";
import { formatDetail, formatNumber, formatRemainingMs } from "./utils";

describe("utils", () => {
  it("formats numbers and remaining lease time with Persian digits", () => {
    expect(formatNumber(10)).toBe("۱۰");
    expect(formatRemainingMs(0)).toBe("منقضی");
    expect(formatRemainingMs(42_000)).toBe("۴۲ ثانیه");
  });

  it("pretty-prints JSON details without hiding raw data", () => {
    const formatted = formatDetail({ role: "admin", count: 2 });
    expect(formatted).toContain('"role": "admin"');
    expect(formatted).toContain("\n");
    expect(formatDetail({})).toBe("—");
    expect(formatDetail(null)).toBe("—");
    expect(formatDetail("متن")).toBe("متن");
  });
});
