import { useEffect, useState } from "react";
import { useParams, Link } from "react-router-dom";
import { z } from "zod";
import { api, ApiError } from "../lib/api";

const previewSchema = z.object({
  valid: z.boolean(),
  channel_id: z.string().nullable().optional(),
  channel_name: z.string().nullable().optional(),
  reason: z.string().nullable().optional(),
});

type Preview = z.infer<typeof previewSchema>;
type Stage = "loading" | "preview" | "auth" | "joining" | "joined" | "error";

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
            p.reason === "channel_full"
              ? "ظرفیت این گفتگو تکمیل شده است."
              : "این لینک دعوت نامعتبر است یا منقضی شده.",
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
        await api("/auth/register", z.unknown(), {
          method: "POST",
          body: { display_name: displayName, password: password || undefined },
          noAuth: true,
        });
        const pair = await api(
          "/auth/login",
          z.object({ access_token: z.string(), refresh_token: z.string() }),
          { method: "POST", body: { display_name: displayName, password: password || "" }, noAuth: true },
        );
        localStorage.setItem("securetalk.admin.access", pair.access_token);
        localStorage.setItem("securetalk.admin.refresh", pair.refresh_token);
      } else {
        const pair = await api(
          "/auth/login",
          z.object({ access_token: z.string(), refresh_token: z.string() }),
          { method: "POST", body: { display_name: displayName, password }, noAuth: true },
        );
        localStorage.setItem("securetalk.admin.access", pair.access_token);
        localStorage.setItem("securetalk.admin.refresh", pair.refresh_token);
      }
      await join();
    } catch (e) {
      const detail = e instanceof ApiError ? e.message : "خطای نامشخص";
      setStage("auth");
      setMessage(
        detail === "invite_required"
          ? "ثبت‌نام فقط با کد دعوت ادمین ممکن است؛ از ادمین بخواهید برای شما کد ثبت‌نام بسازد."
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
      setMessage(e instanceof ApiError ? e.message : "عضویت ناموفق بود.");
    }
  }

  const card: React.CSSProperties = {
    maxWidth: 420,
    margin: "12vh auto 0",
    padding: 28,
    borderRadius: 16,
    background: "#111721",
    border: "1px solid #253041",
    color: "#EDF2F7",
    fontFamily: "system-ui, sans-serif",
    textAlign: "right",
    direction: "rtl" as const,
  };
  const input: React.CSSProperties = {
    width: "100%",
    boxSizing: "border-box",
    padding: "10px 12px",
    borderRadius: 10,
    border: "1px solid #253041",
    background: "#0A0E14",
    color: "#EDF2F7",
    marginBottom: 12,
  };
  const btn: React.CSSProperties = {
    width: "100%",
    padding: "11px 0",
    borderRadius: 10,
    border: "none",
    background: "#2EE6A8",
    color: "#06120D",
    fontWeight: 700,
    cursor: "pointer",
    marginBottom: 8,
  };
  const ghost: React.CSSProperties = {
    ...btn,
    background: "transparent",
    border: "1px solid #253041",
    color: "#8CA0B3",
  };

  if (stage === "loading") {
    return (
      <div style={card}>
        <p style={{ color: "#8CA0B3" }}>در حال بررسی لینک دعوت…</p>
      </div>
    );
  }

  if (stage === "error") {
    return (
      <div style={card}>
        <h1 style={{ fontSize: 20, marginBottom: 8 }}>دعوت گفتگوی خصوصی</h1>
        <p style={{ color: "#FF5470" }}>{message}</p>
        <p style={{ color: "#8CA0B3", fontSize: 13 }}>
          اگر فکر می‌کنید این اشتباه است، از دوستتان بخواهید لینک تازه‌ای بفرستد.
        </p>
        <Link to="/login" style={{ color: "#2EE6A8" }}>ورود به داشبورد</Link>
      </div>
    );
  }

  if (stage === "joined") {
    return (
      <div style={card}>
        <h1 style={{ fontSize: 22, marginBottom: 8 }}>✓ عضو گفتگو شدید</h1>
        <p>
          «{preview?.channel_name}» اکنون در فهرست گفتگوهای شماست.
        </p>
        <p style={{ color: "#8CA0B3", fontSize: 13 }}>
          اپلیکیشن اندروید را باز کنید یا روی دستگاه جدید با همان نام نمایشی وارد شوید.
        </p>
        <a href={appLink} style={{ ...btn, display: "block", textAlign: "center", textDecoration: "none" }}>
          باز کردن در اپلیکیشن
        </a>
        <Link to="/" style={{ color: "#8CA0B3", fontSize: 13 }}>بازگشت</Link>
      </div>
    );
  }

  if (stage === "joining") {
    return (
      <div style={card}>
        <p style={{ color: "#8CA0B3" }}>در حال عضویت…</p>
      </div>
    );
  }

  // stage === "preview" or "auth"
  return (
    <div style={card}>
      <h1 style={{ fontSize: 22, marginBottom: 4 }}>دعوت به گفتگوی خصوصی</h1>
      <p style={{ color: "#2EE6A8", fontWeight: 700, marginBottom: 16 }}>
        «{preview?.channel_name}»
      </p>
      {message && <p style={{ color: "#FF5470", fontSize: 13 }}>{message}</p>}
      <input
        style={input}
        placeholder="نام نمایشی"
        value={displayName}
        onChange={(e) => setDisplayName(e.target.value)}
      />
      <input
        style={input}
        type="password"
        placeholder="رمز عبور (اختیاری در ثبت‌نام)"
        value={password}
        onChange={(e) => setPassword(e.target.value)}
      />
      <button style={btn} onClick={() => authenticate("login")}>
        ورود و عضویت
      </button>
      <button style={ghost} onClick={() => authenticate("register")}>
        ساخت حساب جدید و عضویت
      </button>
      <p style={{ color: "#8CA0B3", fontSize: 12 }}>
        با باز کردن این لینک، eligibility عضویت تأیید می‌شود؛ احراز هویت و مجوز سمت سرور همچنان اعمال می‌گردد.
      </p>
      <a href={appLink} style={{ color: "#26C6DA", fontSize: 13 }}>
        باز کردن در اپلیکیشن اندروید (securetalk://)
      </a>
    </div>
  );
}
