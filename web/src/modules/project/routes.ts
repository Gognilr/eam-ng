import type { RouteRecordRaw } from "vue-router";

const pages = (path: string, code: string): RouteRecordRaw[] => [
  { path: path.slice(1) + "/:id?", name: code, meta: { menuPath: path, pageCode: code },
    component: () => import("./EngineeringDesk.vue") },
];
export const engineeringRoutes = {
  "/project/projects": pages("/project/projects", "project.project.list"),
  "/moc/mocs": pages("/moc/mocs", "moc.moc.list"),
};
