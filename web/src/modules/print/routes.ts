import type { RouteRecordRaw } from "vue-router";
export const printRoutes: RouteRecordRaw[] = [
  {
    path: "print/templates",
    name: "print-templates",
    component: () => import("./views/PrintTemplateView.vue"),
    meta: { menuPath: "/print/templates", pageCode: "print" },
  },
];
