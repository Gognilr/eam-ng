import type { RouteRecordRaw } from "vue-router";

export const demoRequestRoutes: RouteRecordRaw[] = [
  {
    path: "demo/requests",
    name: "demo-requests",
    component: () => import("./views/DemoRequestListView.vue"),
    meta: { menuPath: "/demo/requests" },
  },
  {
    path: "demo/requests/new",
    name: "demo-request-create",
    component: () => import("./views/DemoRequestCreateView.vue"),
    meta: { menuPath: "/demo/requests" },
  },
  {
    path: "demo/requests/:id",
    name: "demo-request-detail",
    component: () => import("./views/DemoRequestDetailView.vue"),
    meta: { menuPath: "/demo/requests" },
  },
];
