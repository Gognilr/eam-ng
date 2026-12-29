import type { RouteRecordRaw } from "vue-router";

const pages: RouteRecordRaw[] = [
  { path: "report/monthly/:id", name: "report.monthly.detail", meta: { menuPath: "/report", pageCode: "report.monthly.detail" },
    component: () => import("./ManagementDesk.vue") },
  { path: "report/manage", name: "report.manage", meta: { menuPath: "/report", pageCode: "report.manage" },
    component: () => import("./ManagementDesk.vue") },
  { path: "report/:id?", name: "report.kpi.list", meta: { menuPath: "/report", pageCode: "report.kpi.list" },
    component: () => import("./MonthlyTrial.vue") },
];
function entry(path:string, name:string, component:RouteRecordRaw["component"]): RouteRecordRaw[] {
  return [{ path:path.slice(1), name, meta:{ menuPath:path, pageCode:name }, component:component! }];
}
export const reportRoutes = {
  "/report": pages,
  "/report/dashboard": entry("/report/dashboard","report.dashboard.list",()=>import("./ManagementBoard.vue")),
  "/spare/items": entry("/spare/items","spare.catalog.list",()=>import("./PartsDesk.vue")),
  "/submission": entry("/submission","submission.log.list",()=>import("./SubmissionDesk.vue")),
};
