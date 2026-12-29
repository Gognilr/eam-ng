import type { RouteRecordRaw } from "vue-router";

const pages: RouteRecordRaw[] = [
  { path: "report/:id?", name: "report.kpi.list", meta: { menuPath: "/report", pageCode: "report.kpi.list" },
    component: () => import("./MonthlyTrial.vue") },
];
export const reportRoutes = { "/report": pages };
