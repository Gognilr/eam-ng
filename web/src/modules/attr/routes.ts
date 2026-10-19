import type { RouteRecordRaw } from "vue-router";

export const attrRoutes: RouteRecordRaw[] = [
  {
    path: "attr/templates",
    name: "attr-templates",
    component: () => import("./views/TemplateDesignerView.vue"),
    meta: { menuPath: "/attr/templates" },
  },
];
