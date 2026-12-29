import { createRouter, createWebHistory, type RouteRecordRaw } from "vue-router";
import type { components } from "@/api/generated/schema";
import { useAuthStore } from "@/app/stores/auth";
import AppShell from "@/app/layouts/AppShell.vue";
import LoginView from "@/modules/iam/views/LoginView.vue";
import ChangePasswordView from "@/modules/iam/views/ChangePasswordView.vue";
import NotAvailableView from "@/app/views/NotAvailableView.vue";
import WorkbenchView from "@/modules/workbench/WorkbenchView.vue";
import { changeRoutes, equipmentRoutes, verificationRoutes } from "@/modules/asset/routes";
import { demoRequestRoutes } from "@/modules/demo/routes";
import { approvalFlowRoutes, approvalRoutes } from "@/modules/approval/routes";
import { notifyRoutes } from "@/modules/notify/routes";
import { attrRoutes } from "@/modules/attr/routes";
import { ruleRoutes } from "@/modules/rule/routes";
import { importsRoutes } from "@/modules/imports/routes";
import { printRoutes } from "@/modules/print/routes";
import { searchRoutes } from "@/modules/search/routes";
import { opsRoutes } from "@/modules/ops/routes";
import { engineeringRoutes } from "@/modules/project/routes";
import { permitRoutes } from "@/modules/permit/routes";
import { specialtyRoutes } from "@/modules/specialty/routes";
import { reportRoutes } from "@/modules/report/routes";
import { pmRoutes } from "@/modules/pm/routes";
import { learningRoutes } from "@/modules/knowledge/routes";
import { repairRoutes } from "@/modules/maint/routes";
import { fieldRoutes, inspectionAnomalyRoutes, inspectionMenus, inspectionPlanRoutes, inspectionRecordRoutes, inspectionReportRoutes, inspectionRouteRoutes, inspectionStandardRoutes, inspectionTaskRoutes } from "@/modules/inspection/routes";

type AuthMenuItem = NonNullable<components["schemas"]["CurrentUser"]["menus"]>[number];

const shellRoutes: RouteRecordRaw[] = [
  {
    path: "/login",
    name: "login",
    component: LoginView,
    meta: { public: true },
  },
  {
    path: "/change-password",
    name: "change-password",
    component: ChangePasswordView,
  },
  {
    path: "/",
    name: "app-shell",
    component: AppShell,
    children: [
      {
        path: "",
        name: "workbench",
        component: WorkbenchView,
      },
    ],
  },
  {
    path: "/:pathMatch(.*)*",
    name: "not-available",
    component: NotAvailableView,
  },
];

export const router = createRouter({
  history: createWebHistory(),
  routes: shellRoutes,
});

const routeSets: Record<string, RouteRecordRaw[]> = {
  "/asset/equipments": [...equipmentRoutes, ...verificationRoutes],
  "/asset/quality": [{
    path: "asset/quality", name: "asset-quality",
    component: () => import("@/modules/asset/views/AssetQualityView.vue"),
    meta: { menuPath: "/asset/quality", pageCode: "asset.quality.report" },
  }],
  "/asset/classes": [{
    path: "asset/classes", name: "asset-classes",
    component: () => import("@/modules/asset/views/AssetClassesView.vue"),
    meta: { menuPath: "/asset/classes", pageCode: "asset.class.list" },
  }],
  "/config/setup": [{
    path: "config/setup", name: "config-setup",
    component: () => import("@/modules/config/views/SetupView.vue"),
    meta: { menuPath: "/config/setup", pageCode: "config.setup" },
  }],
  "/asset/changes": changeRoutes,
  "/asset/verify-records": verificationRoutes,
  "/demo/requests": demoRequestRoutes,
  "/approval/todo": [...approvalRoutes, ...verificationRoutes],
  "/approval/flows": approvalFlowRoutes,
  "/notify/messages": notifyRoutes,
  "/attr/templates": attrRoutes,
  "/rule/sets": ruleRoutes,
  "/imports": importsRoutes,
  "/print/templates": printRoutes,
  "/search": searchRoutes,
  "/ops": opsRoutes,
  ...learningRoutes,
  ...pmRoutes,
  ...specialtyRoutes,
  ...permitRoutes,
  ...engineeringRoutes,
  ...reportRoutes,
  ...repairRoutes,
  ...fieldRoutes,
  [inspectionMenus.standard]: inspectionStandardRoutes,
  [inspectionMenus.route]: inspectionRouteRoutes,
  [inspectionMenus.plan]: inspectionPlanRoutes,
  [inspectionMenus.task]: inspectionTaskRoutes,
  [inspectionMenus.record]: inspectionRecordRoutes,
  [inspectionMenus.anomaly]: inspectionAnomalyRoutes,
  [inspectionMenus.report]: inspectionReportRoutes,
};
const removeMenuRoutes: Array<() => void> = [];
let registeredMenuKey = "";

export function routesForMenuPath(routePath: string | null | undefined): RouteRecordRaw[] {
  return routePath ? (routeSets[routePath] ?? []) : [];
}

export function flattenMenuTree(
  menus: AuthMenuItem[] | undefined,
): Array<AuthMenuItem & { depth: number }> {
  const flattened: Array<AuthMenuItem & { depth: number }> = [];
  const visit = (items: AuthMenuItem[], depth: number): void => {
    for (const item of items) {
      flattened.push({ ...item, depth });
      visit(item.children ?? [], depth + 1);
    }
  };
  visit(menus ?? [], 0);
  return flattened;
}

export function localRegisteredRoute(routePath: string | null | undefined): string | undefined {
  if (
    !routePath ||
    !routePath.startsWith("/") ||
    routePath.startsWith("//") ||
    routePath.includes("\\") ||
    /[\u0000-\u001f]/.test(routePath)
  ) return undefined;
  const resolved = router.resolve(routePath);
  return resolved.name && resolved.name !== "not-available" ? routePath : undefined;
}

export function localWorkspaceRedirect(target: unknown): string | undefined {
  if (typeof target !== "string") return undefined;
  // 当前工作区路由的路径段为固定英文或 UUID，不需要百分号编码；原单的查询保留原样。
  const path = target.split(/[?#]/, 1)[0];
  if (!path || path.includes("%")) return undefined;
  const local = localRegisteredRoute(target);
  if (local && router.resolve(local).matched.some((record) => record.name === "app-shell")) {
    return local;
  }
}

export function registerMenuRoutes(menus: AuthMenuItem[] | undefined): void {
  const flattened = flattenMenuTree(menus);
  const menuKey = JSON.stringify(flattened.map((menu) => [menu.code, menu.routePath]));
  if (menuKey === registeredMenuKey) return;
  for (const remove of removeMenuRoutes.splice(0)) remove();
  const added = new Set<string>();
  for (const menu of flattened) {
    for (const route of routesForMenuPath(menu.routePath)) {
      const routeKey = String(route.name ?? route.path);
      if (added.has(routeKey)) continue;
      added.add(routeKey);
      removeMenuRoutes.push(router.addRoute("app-shell", route));
    }
  }
  registeredMenuKey = menuKey;
}

router.beforeEach(async (to) => {
  const auth = useAuthStore();
  if (to.name === "login") {
    return auth.isAuthenticated ? "/" : true;
  }

  if (!auth.user) {
    try {
      await auth.loadCurrentUser();
    } catch {
      return { name: "login", query: { redirect: to.fullPath } };
    }
  }

  const user = auth.user;
  if (!user) return { name: "login" };
  registerMenuRoutes(user.menus);

  if (user.mustChangePassword && to.name !== "change-password") {
    const destination = localWorkspaceRedirect(to.fullPath);
    return {
      name: "change-password",
      query: destination && destination !== "/" ? { redirect: destination } : undefined,
    };
  }

  if (to.name === "not-available" && router.resolve(to.fullPath).name !== "not-available") {
    return to.fullPath;
  }
  if (!user.mustChangePassword && to.name === "change-password") {
    return { name: "workbench" };
  }
  return true;
});
