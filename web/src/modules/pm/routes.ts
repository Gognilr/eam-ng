import type { RouteRecordRaw } from "vue-router";

const pages: RouteRecordRaw[] = [
  { path: "pm", name: "pm.due.list", meta: { menuPath: "/pm", pageCode: "pm.due.list" },
    component: () => import("./MaintenanceDesk.vue") },
  { path: "pm/:kind/:id", name: "pm.register.detail", meta: { menuPath: "/pm", pageCode: "pm.register.detail" },
    component: () => import("./MaintenanceDesk.vue") },
];
export const pmRoutes = { "/pm": pages };
