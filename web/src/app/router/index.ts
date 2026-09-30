import { createRouter, createWebHistory, type RouteRecordRaw } from "vue-router";
import type { components } from "@/api/generated/schema";
import { useAuthStore } from "@/app/stores/auth";
import AppShell from "@/app/layouts/AppShell.vue";
import LoginView from "@/modules/iam/views/LoginView.vue";
import ChangePasswordView from "@/modules/iam/views/ChangePasswordView.vue";
import NotAvailableView from "@/app/views/NotAvailableView.vue";
import { demoRequestRoutes } from "@/modules/demo/routes";
import { approvalFlowRoutes, approvalRoutes } from "@/modules/approval/routes";
import { notifyRoutes } from "@/modules/notify/routes";
import { attrRoutes } from "@/modules/attr/routes";
import { ruleRoutes } from "@/modules/rule/routes";
import { importsRoutes } from "@/modules/imports/routes";
import { printRoutes } from "@/modules/print/routes";
import { searchRoutes } from "@/modules/search/routes";
import { opsRoutes } from "@/modules/ops/routes";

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
    children: [],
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
  "/demo/requests": demoRequestRoutes,
  "/approval/todo": approvalRoutes,
  "/approval/flows": approvalFlowRoutes,
  "/notify/messages": notifyRoutes,
  "/attr/templates": attrRoutes,
  "/rule/sets": ruleRoutes,
  "/imports": importsRoutes,
  "/print/templates": printRoutes,
  "/search": searchRoutes,
  "/ops": opsRoutes,
};
const removeMenuRoutes: Array<() => void> = [];
let registeredMenuKey = "";

export function routesForMenuPath(routePath: string | null | undefined): RouteRecordRaw[] {
  return routePath ? (routeSets[routePath] ?? []) : [];
}

export function registerMenuRoutes(menus: AuthMenuItem[] | undefined): void {
  const menuKey = JSON.stringify((menus ?? []).map((menu) => [menu.code, menu.routePath]));
  if (menuKey === registeredMenuKey) return;
  for (const remove of removeMenuRoutes.splice(0)) remove();
  for (const menu of menus ?? []) {
    for (const route of routesForMenuPath(menu.routePath)) {
      removeMenuRoutes.push(router.addRoute("app-shell", route));
    }
  }
  registeredMenuKey = menuKey;
}

function firstMenuPath(menus: AuthMenuItem[] | undefined): string | undefined {
  return (
    (menus ?? []).find((menu) => routesForMenuPath(menu.routePath).length > 0)?.routePath ??
    undefined
  );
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

  if (to.name === "not-available" && router.resolve(to.fullPath).name !== "not-available") {
    return to.fullPath;
  }

  if (user.mustChangePassword && to.name !== "change-password") {
    return { name: "change-password" };
  }
  if (!user.mustChangePassword && to.name === "change-password") {
    return firstMenuPath(user.menus) ?? { name: "not-available" };
  }
  if (to.path === "/") {
    return firstMenuPath(user.menus) ?? { name: "not-available" };
  }
  return true;
});
