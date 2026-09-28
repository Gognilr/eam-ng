import type { RouteRecordRaw } from "vue-router";

export const approvalRoutes: RouteRecordRaw[] = [
  {
    path: "approval/todo",
    name: "approval-todo",
    component: () => import("./views/TodoListView.vue"),
    meta: { menuPath: "/approval/todo" },
  },
];
