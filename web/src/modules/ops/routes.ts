import type { RouteRecordRaw } from "vue-router";
export const opsRoutes: RouteRecordRaw[] = [
  {
    path: "ops",
    name: "ops",
    component: () => import("./views/OpsConsoleView.vue"),
    meta: { menuPath: "/ops", pageCode: "ops" },
  },
];
