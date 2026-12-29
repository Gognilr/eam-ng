import type { RouteRecordRaw } from "vue-router";

const pages: RouteRecordRaw[] = [
  { path: "specialty/:id?", name: "specialty.compliance.list", meta: { menuPath: "/specialty", pageCode: "specialty.compliance.list" },
    component: () => import("./ComplianceDesk.vue") },
];
export const specialtyRoutes = { "/specialty": pages };
