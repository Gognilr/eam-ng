import type { RouteRecordRaw } from "vue-router";

export const ruleRoutes: RouteRecordRaw[] = [
  {
    path: "rule/sets",
    name: "rule-sets",
    component: () => import("./views/RuleSetManagementView.vue"),
    meta: { menuPath: "/rule/sets" },
  },
];
