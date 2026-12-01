import GenericListPage, { TruncatedId, UnknownBadge } from "./GenericListPage";
import { membershipSchema, type Membership } from "../lib/schemas";
import { Badge } from "../components/ui/badge";

export default function MembershipsPage() {
  return (
    <GenericListPage<Membership>
      title="مدیریت عضویت‌ها"
      description="عضویت‌های کانال‌ها گزارش‌شده از سرور."
      queryKey="memberships"
      path="/admin/memberships"
      itemSchema={membershipSchema}
      columns={[
        { header: "کانال", cell: (m) => m.channel_name ?? <TruncatedId id={m.channel_id} /> },
        { header: "شناسه کانال", cell: (m) => <TruncatedId id={m.channel_id} /> },
        { header: "کاربر", cell: (m) => m.user_display_name ?? <TruncatedId id={m.user_id} /> },
        { header: "شناسه کاربر", cell: (m) => <TruncatedId id={m.user_id} /> },
        { header: "نقش", cell: (m) => (m.role ? <Badge variant="secondary">{m.role}</Badge> : <UnknownBadge />) },
        { header: "تاریخ عضویت", cell: (m) => (m.joined_at ? new Date(m.joined_at).toLocaleDateString("fa-IR") : "—") },
      ]}
    />
  );
}
