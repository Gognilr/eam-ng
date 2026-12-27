import type { RouteRecordRaw } from "vue-router";

const list = "/maint/work-orders";
function page(path: string, name: string, menuPath = list): RouteRecordRaw {
  return {
    path: path.slice(1),
    name,
    component: () => import("./RepairWorkspace.vue"),
    meta: { menuPath, pageCode: name },
  };
}
export const repairRoutes = {
  "/maint/failures": [
    page("/maint/failures", "maint.failure.list", "/maint/failures"),
    page("/maint/failures/source/:orderId", "maint.failure.source", "/maint/failures"),
    page("/maint/failures/:id", "maint.failure.detail", "/maint/failures"),
  ],
  "/maint/phenomena": [page("/maint/phenomena", "maint.failure.config", "/maint/phenomena")],
  [list]: [
    page(list, "maint.work-order.list"),
    page(list + "/new", "maint.work-order.form"),
    page(list + "/:id", "maint.work-order.detail"),
    page(list + "/:id/dispatch", "maint.dispatch.form"),
  ],
  [list + "/mine"]: [page(list + "/mine", "maint.work-order.mine", list + "/mine")],
};
