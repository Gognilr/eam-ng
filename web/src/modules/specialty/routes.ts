import type { RouteRecordRaw } from "vue-router";

const pages: RouteRecordRaw[] = [
  { path: "specialty/:id?", name: "specialty.compliance.list", meta: { menuPath: "/specialty", pageCode: "specialty.compliance.list" },
    component: () => import("./ComplianceDesk.vue") },
];
const records: RouteRecordRaw[] = [
  { path: "specialty/records/:id?", name: "specialty.record.list",
    meta: { menuPath: "/specialty/records", pageCode: "specialty.record.list" },
    component: () => import("./ProfessionalDesk.vue") },
];
export const specialtyRoutes = { "/specialty": pages, "/specialty/records": records };
