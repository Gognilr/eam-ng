import type { RouteRecordRaw } from "vue-router";
export const importsRoutes: RouteRecordRaw[] = [
  {
    path: "imports",
    name: "imports",
    component: () => import("./views/ImportWizardView.vue"),
    meta: { menuPath: "/imports", pageCode: "imports" },
  },
];
