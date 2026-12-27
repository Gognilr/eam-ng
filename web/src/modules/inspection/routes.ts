import type { RouteRecordRaw } from "vue-router";

const id = ":id([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})";
export const inspectionMenus = {
  standard: "/inspection/standards",
  route: "/inspection/routes",
  plan: "/inspection/plans",
  task: "/inspection/tasks",
} as const;

function entry(
  path: string,
  name: string,
  menuPath: string,
  permission: string,
  workspace: string,
): RouteRecordRaw {
  return {
    path: path.slice(1),
    name,
    component: () => import("./views/InspectionWorkspace.vue"),
    meta: { menuPath, pageCode: name, inspectionPermission: permission, workspace },
  };
}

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
  ),
  entry(
    inspectionMenus.task + "/" + id,
    "inspection.task.detail",
    inspectionMenus.task,
    "inspection:task:view",
    "tasks",
  ),
];
