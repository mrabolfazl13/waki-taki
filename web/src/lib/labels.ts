/**
 * Persian (fa-IR) presentation metadata for backend enum/event/config keys.
 *
 * The backend intentionally reports machine-readable identifiers
 * (`ws.join_rate_limited`, `floor_lease_seconds`, ...). The admin UI keeps
 * those raw codes visible for debugging, but every human-facing label and
 * explanation is defined here so the whole console stays Persian/RTL and
 * new backend events cannot silently render as untranslated English.
 */

export type BadgeVariant = "default" | "secondary" | "destructive" | "warning" | "success" | "outline";

const SEVERITY_FA: Record<string, string> = {
  critical: "بحرانی",
  high: "بالا",
  medium: "متوسط",
  low: "کم",
  info: "اطلاع",
  warning: "هشدار",
};

export function severityFa(severity: string): string {
  const key = severity.toLowerCase();
  return SEVERITY_FA[key] ?? severity;
}

export const SECURITY_EVENT_TYPES = [
  "app.crash",
  "auth.login_failed",
  "auth.refresh_reuse",
  "signup.invite_invalid",
  "invite.invalid_use",
  "device.revoked",
  "channel.epoch_rotated",
  "channel.member_removed",
  "media.replay",
  "media.epoch_mismatch",
  "ws.unauthorized_join",
  "ws.join_rate_limited",
  "ws.floor_rate_limited",
] as const;

export interface SecurityEventMeta {
  label: string;
  hint: string;
}

const SECURITY_EVENT_META: Record<string, SecurityEventMeta> = {
  "app.crash": {
    label: "کرش اپلیکیشن",
    hint: "گزارش خطای ثبت‌نشده از اپلیکیشن اندروید دریافت شد.",
  },
  "auth.login_failed": {
    label: "ورود ناموفق",
    hint: "تلاش برای ورود با نام کاربری یا رمز عبور نادرست.",
  },
  "auth.refresh_reuse": {
    label: "استفادهٔ مجدد از توکن تازه‌سازی",
    hint: "توکن تازه‌سازی مصرف‌شده دوباره استفاده شد؛ نشست باطل می‌شود.",
  },
  "signup.invite_invalid": {
    label: "کد دعوت ثبت‌نام نامعتبر",
    hint: "ثبت‌نام با کد دعوت نامعتبر، منقضی یا مصرف‌شده تلاش شد.",
  },
  "invite.invalid_use": {
    label: "استفادهٔ نامعتبر از دعوت کانال",
    hint: "کد دعوت کانال نامعتبر یا بیش از حد مجاز استفاده شد.",
  },
  "device.revoked": {
    label: "لغو دستگاه",
    hint: "دستگاه کاربر لغو و از دریافت کلیدها و رسانه قطع شد.",
  },
  "channel.epoch_rotated": {
    label: "چرخش دورهٔ رمزنگاری کانال (Epoch)",
    hint: "دورهٔ کلید کانال افزایش یافت و فریم‌های دورهٔ قدیمی دیگر پذیرفته نمی‌شوند.",
  },
  "channel.member_removed": {
    label: "حذف عضو از کانال",
    hint: "عضوی از کانال حذف شد؛ کلیدهای کانال می‌چرخند.",
  },
  "media.replay": {
    label: "بازپخش فریم صوتی",
    hint: "فریم رسانه با شمارهٔ ترتیب تکراری یا قدیمی رد شد.",
  },
  "media.epoch_mismatch": {
    label: "عدم تطابق دورهٔ فریم صوتی",
    hint: "فریم رسانه با Epoch قدیمی یا نامعتبر ارسال شده بود.",
  },
  "ws.unauthorized_join": {
    label: "تلاش غیرمجاز برای اتصال به کانال",
    hint: "کاربر بدون عضویت یا با دستگاه نامعتبر درخواست join فرستاد.",
  },
  "ws.join_rate_limited": {
    label: "محدودیت نرخ فریم‌های join",
    hint: "بیش از ۱۰ فریم join در ۱۰ ثانیه از یک دستگاه در WebSocket.",
  },
  "ws.floor_rate_limited": {
    label: "محدودیت نرخ درخواست‌های کف صحبت",
    hint: "بیش از ۱۰ درخواست floor.request در ۱۰ ثانیه از یک دستگاه.",
  },
};

export function securityEventLabel(type: string): string {
  return SECURITY_EVENT_META[type]?.label ?? type;
}

export function securityEventHint(type: string): string {
  return SECURITY_EVENT_META[type]?.hint ?? "جزئیات این رویداد از سرور دریافت شده است.";
}

export function roleFa(role: string): string {
  switch (role) {
    case "admin":
      return "مدیر سیستم";
    case "user":
      return "کاربر";
    case "member":
      return "عضو";
    case "owner":
      return "مالک";
    default:
      return role;
  }
}

export function statusFa(disabled: boolean | undefined): string {
  return disabled ? "غیرفعال" : "فعال";
}

const AUDIT_ACTION_META: Record<string, SecurityEventMeta> = {
  "invite.created": {
    label: "ساخت کد دعوت ثبت‌نام",
    hint: "یک کد دعوت ثبت‌نام جدید ایجاد شد.",
  },
  "invite.revoked": {
    label: "لغو کد دعوت ثبت‌نام",
    hint: "کد دعوت ثبت‌نام استفاده‌نشده حذف شد.",
  },
  "user.disable": {
    label: "غیرفعال‌سازی کاربر",
    hint: "حساب کاربر توسط مدیر غیرفعال شد.",
  },
  "user.enable": {
    label: "فعال‌سازی کاربر",
    hint: "حساب کاربر توسط مدیر دوباره فعال شد.",
  },
  "user.role": {
    label: "تغییر نقش کاربر",
    hint: "نقش حساب کاربر تغییر داده شد.",
  },
  "settings.update": {
    label: "تغییر تنظیمات سیستم",
    hint: "یک یا چند کلید عملیاتی سامانه تغییر کرد.",
  },
};

export function auditActionLabel(action: string): string {
  return AUDIT_ACTION_META[action]?.label ?? action;
}

export function auditActionHint(action: string): string {
  return AUDIT_ACTION_META[action]?.hint ?? "اقدام مدیریتی ثبت‌شده در گزارش حسابرسی.";
}

export interface ConfigFieldMeta {
  label: string;
  hint: string;
  group: "limits" | "floor" | "channels" | "tokens" | "other";
}

export const CONFIG_GROUP_LABELS: Record<ConfigFieldMeta["group"], string> = {
  limits: "محدودیت نرخ و امنیت",
  floor: "کف صحبت (Floor) و رسانه",
  channels: "کانال و دعوت",
  tokens: "نشست و توکن",
  other: "سایر تنظیمات",
};

export const CONFIG_GROUP_ORDER: ConfigFieldMeta["group"][] = [
  "limits",
  "floor",
  "channels",
  "tokens",
  "other",
];

const CONFIG_FIELD_META: Record<string, ConfigFieldMeta> = {
  auth_rate_limit: {
    label: "سقف تلاش ورود/ثبت‌نام",
    hint: "تعداد درخواست مجاز احراز هویت در هر پنجرهٔ زمانی.",
    group: "limits",
  },
  auth_rate_window_seconds: {
    label: "پنجرهٔ زمانی محدودیت احراز هویت",
    hint: "طول پنجره بر حسب ثانیه برای محدودیت نرخ احراز هویت.",
    group: "limits",
  },
  invite_join_rate_limit: {
    label: "سقف ورود با دعوت کانال",
    hint: "تعداد درخواست‌های join با کد دعوت در هر پنجره.",
    group: "limits",
  },
  invite_create_rate_limit: {
    label: "سقف ساخت دعوت کانال",
    hint: "تعداد درخواست‌های ساخت کد دعوت در هر پنجره.",
    group: "limits",
  },
  ws_join_rate_limit: {
    label: "سقف فریم join در WebSocket",
    hint: "حداکثر فریم join مجاز برای هر دستگاه در هر پنجره (فاز ۴).",
    group: "limits",
  },
  ws_join_rate_window_seconds: {
    label: "پنجرهٔ محدودیت join در WebSocket",
    hint: "طول پنجره بر حسب ثانیه برای سقف فریم join.",
    group: "limits",
  },
  floor_rate_limit: {
    label: "سقف درخواست کف صحبت",
    hint: "حداکثر درخواست کف صحبت برای هر دستگاه در هر پنجره.",
    group: "limits",
  },
  floor_rate_window_seconds: {
    label: "پنجرهٔ محدودیت درخواست کف",
    hint: "طول پنجره بر حسب ثانیه برای محدودیت درخواست کف.",
    group: "limits",
  },
  ws_floor_rate_limit: {
    label: "سقف فریم floor.request در WebSocket",
    hint: "حداکثر درخواست کف از هر دستگاه در هر پنجره (فاز ۴).",
    group: "limits",
  },
  ws_floor_rate_window_seconds: {
    label: "پنجرهٔ محدودیت floor.request در WebSocket",
    hint: "طول پنجره بر حسب ثانیه برای محدودیت floor.request.",
    group: "limits",
  },
  floor_lease_seconds: {
    label: "مدت اجارهٔ کف صحبت",
    hint: "مدت اعتبار کف صحبت برای هر سخنران بر حسب ثانیه.",
    group: "floor",
  },
  floor_request_timeout_seconds: {
    label: "مهلت انتظار درخواست کف",
    hint: "حداکثر زمان انتظار برای پاسخ سرور به درخواست کف.",
    group: "floor",
  },
  floor_queue_depth: {
    label: "ظرفیت صف کف صحبت",
    hint: "حداکثر تعداد دستگاه‌های در انتظار در صف هر کانال.",
    group: "floor",
  },
  media_replay_window: {
    label: "پنجرهٔ جلوگیری از بازپخش رسانه",
    hint: "تعداد شماره‌های ترتیب (seq) نگهداری‌شده برای رد فریم تکراری.",
    group: "floor",
  },
  envelope_ttl_hours: {
    label: "مدت نگهداری پاکت‌های کلید",
    hint: "پاکت‌های کلید فرستنده پس از این مدت حذف می‌شوند (ساعت).",
    group: "floor",
  },
  max_channel_members: {
    label: "حداکثر اعضای کانال",
    hint: "سقف تعداد اعضای هر کانال که سرور اعمال می‌کند.",
    group: "channels",
  },
  invite_ttl_hours: {
    label: "مدت اعتبار دعوت کانال",
    hint: "کد دعوت کانال پس از این مدت منقضی می‌شود (ساعت).",
    group: "channels",
  },
  invite_max_uses: {
    label: "سقف استفاده از دعوت کانال",
    hint: "حداکثر تعداد استفاده‌های مجاز از یک کد دعوت.",
    group: "channels",
  },
  access_token_minutes: {
    label: "مدت اعتبار توکن دسترسی",
    hint: "توکن دسترسی پس از این مدت منقضی می‌شود (دقیقه).",
    group: "tokens",
  },
  refresh_token_days: {
    label: "مدت اعتبار توکن تازه‌سازی",
    hint: "نشست کاربر تا این مدت قابل تمدید است (روز).",
    group: "tokens",
  },
};

export function configFieldMeta(key: string): ConfigFieldMeta {
  return (
    CONFIG_FIELD_META[key] ?? {
      label: key,
      hint: "مقدار عملیاتی گزارش‌شده توسط سرور.",
      group: "other",
    }
  );
}

export interface SettingMeta {
  label: string;
  hint: string;
}

export const SETTING_META: Record<string, SettingMeta> = {
  registration_enabled: {
    label: "اجازهٔ ثبت‌نام حساب جدید",
    hint: "اگر خاموش باشد، ثبت‌نام کاربران جدید از سرور رد می‌شود.",
  },
  maintenance_mode: {
    label: "حالت تعمیر و نگهداری",
    hint: "برای اعلام توقف موقت سرویس به کاربران.",
  },
  invite_creation_enabled: {
    label: "اجازهٔ ساخت کد دعوت",
    hint: "ساخت دعوت‌نامه‌های ثبت‌نام و کانال را کنترل می‌کند.",
  },
};

export const FLOOR_STATE_META: Record<string, { label: string; variant: BadgeVariant }> = {
  speaking: { label: "در حال صحبت", variant: "success" },
  expired: { label: "منقضی‌شده", variant: "warning" },
  idle: { label: "بیکار", variant: "secondary" },
};

export function boolFa(value: boolean): string {
  return value ? "بله" : "خیر";
}
