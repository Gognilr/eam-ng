import type { RouteRecordRaw } from "vue-router";

export const approvalRoutes: RouteRecordRaw[] = [
  {
    path: "approval/todo",
    name: "approval-todo",
    component: () => import("./views/TodoListView.vue"),
    meta: { menuPath: "/approval/todo" },
  },
];

export const approvalFlowRoutes: RouteRecordRaw[] = [
  {
    path: "approval/flows",
    name: "approval-flows",
    component: () => import("./views/ApprovalFlowsView.vue"),
    meta: { menuPath: "/approval/flows" },
  },
];
