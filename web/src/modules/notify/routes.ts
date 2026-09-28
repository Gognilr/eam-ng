import type { RouteRecordRaw } from "vue-router";

export const notifyRoutes: RouteRecordRaw[] = [
  {
    path: "notify/messages",
    name: "notify-messages",
    component: () => import("./views/MessageListView.vue"),
    meta: { menuPath: "/notify/messages" },
  },
];
