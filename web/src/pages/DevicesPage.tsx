import GenericListPage, { TruncatedId, UnknownBadge } from "./GenericListPage";
import { deviceSchema, type Device } from "../lib/schemas";
import { Badge } from "../components/ui/badge";

export default function DevicesPage() {
  return (
    <GenericListPage<Device>
      title="مدیریت دستگاه‌ها"
      description="دستگاه‌های ثبت‌شده همه کاربران."
      queryKey="devices"
      path="/admin/devices"
      itemSchema={deviceSchema}
      rowKey={(d) => d.id}
      columns={[
        { header: "شناسه دستگاه", cell: (d) => <TruncatedId id={d.id} /> },
        { header: "شناسه کاربر", cell: (d) => (d.user_id ? <TruncatedId id={d.user_id} /> : <UnknownBadge />) },
        { header: "نام", cell: (d) => d.name ?? <UnknownBadge /> },
        {
          header: "وضعیت",
          cell: (d) =>
            d.revoked_at != null ? (
              <Badge variant="destructive">لغو‌شده</Badge>
            ) : (
              <Badge variant="success">فعال</Badge>
            ),
        },
        {
          header: "تاریخ ثبت",
          cell: (d) => (d.registered_at ? new Date(d.registered_at).toLocaleDateString("fa-IR") : "—"),
        },
      ]}
    />
  );
}
