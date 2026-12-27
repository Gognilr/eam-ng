import type { RouteRecordRaw } from "vue-router";

const id = ":id([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})";
export const inspectionMenus = {
  standard: "/inspection/standards",
  route: "/inspection/routes",
  plan: "/inspection/plans",
  task: "/inspection/tasks",
  record: "/inspection/records",
  anomaly: "/inspection/anomalies",
  report: "/inspection/anomalies/new",
} as const;

function entry(
  path: string,
  name: string,
  menuPath: string,
  permission: string,
  workspace: string,
  pageCode = name,
): RouteRecordRaw {
  return {
    path: path.slice(1),
    name,
    component: () => import("./views/InspectionWorkspace.vue"),
    meta: { menuPath, pageCode, inspectionPermission: permission, workspace },
  };
}

export const inspectionAnomalyRoutes = [
  entry(inspectionMenus.anomaly, "inspection.anomaly.list", inspectionMenus.anomaly,
    "inspection:anomaly:view", "anomalies"),
  entry(inspectionMenus.anomaly + "/" + id, "inspection.anomaly.detail", inspectionMenus.anomaly,
    "inspection:anomaly:view", "anomaly-detail"),
];
export const inspectionReportRoutes = [
  entry(inspectionMenus.report, "inspection.anomaly.report", inspectionMenus.report,
    "inspection:anomaly:report", "anomaly-report"),
];
export const inspectionStandardRoutes = [
  entry(
    inspectionMenus.standard,
    "inspection.standard.config",
    inspectionMenus.standard,
    "inspection:std:edit",
    "standard",
  ),
];
export const inspectionRouteRoutes = [
  entry(
    inspectionMenus.route,
    "inspection.route.list",
    inspectionMenus.route,
    "inspection:route:edit",
    "catalog",
  ),
  entry(
    inspectionMenus.route + "/" + id,
    "inspection.route.detail",
    inspectionMenus.route,
    "inspection:route:edit",
    "catalog-detail",
  ),
  entry(
    inspectionMenus.route + "/new",
    "inspection.route.create",
    inspectionMenus.route,
    "inspection:route:edit",
    "catalog-detail",
  ),
  entry(
    "/inspection/checkpoints/" + id,
    "inspection.checkpoint.detail",
    inspectionMenus.route,
    "inspection:route:edit",
    "catalog-detail",
  ),
  entry(
    "/inspection/checkpoints/new",
    "inspection.checkpoint.create",
    inspectionMenus.route,
    "inspection:route:edit",
    "catalog-detail",
  ),
  entry(
    "/inspection/obj-groups/" + id,
    "inspection.obj-group.detail",
    inspectionMenus.route,
    "inspection:route:edit",
    "catalog-detail",
  ),
  entry(
    "/inspection/obj-groups/new",
    "inspection.obj-group.create",
    inspectionMenus.route,
    "inspection:route:edit",
    "catalog-detail",
  ),
];
export const inspectionPlanRoutes = [
  entry(
    inspectionMenus.plan,
    "inspection.plan.list",
    inspectionMenus.plan,
    "inspection:plan:edit",
    "plans",
  ),
  entry(
    inspectionMenus.plan + "/" + id,
    "inspection.plan.form",
    inspectionMenus.plan,
    "inspection:plan:edit",
    "plan",
  ),
  entry(
    inspectionMenus.plan + "/new",
    "inspection.plan.create",
    inspectionMenus.plan,
    "inspection:plan:edit",
    "plan",
  ),
];
export const inspectionTaskRoutes = [
  entry(
    inspectionMenus.task,
    "inspection.task.list",
    inspectionMenus.task,
    "inspection:task:view",
    "tasks",
    "inspection.task.board",
  ),
  entry(
    inspectionMenus.task + "/" + id,
    "inspection.task.detail",
    inspectionMenus.task,
    "inspection:task:view",
    "task-detail",
  ),
  entry(
    inspectionMenus.task + "/" + id + "/records/" + id.replace(":id", ":recordId"),
    "inspection.task.record",
    inspectionMenus.task,
    "inspection:record:view",
    "record",
    "inspection.record.detail",
  ),
];
export const inspectionRecordRoutes = [
  entry(
    inspectionMenus.record,
    "inspection.record.list",
    inspectionMenus.record,
    "inspection:record:view",
    "records",
  ),
  entry(
    inspectionMenus.record + "/" + id.replace(":id", ":recordId"),
    "inspection.record.detail",
    inspectionMenus.record,
    "inspection:record:view",
    "record",
  ),
];
