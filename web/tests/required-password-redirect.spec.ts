import { mount } from "@vue/test-utils";
import { createPinia, setActivePinia } from "pinia";
import ElementPlus from "element-plus";
import { expect, it, vi } from "vitest";
import type { CurrentUser } from "@/api/auth";
import { localWorkspaceRedirect, registerMenuRoutes, router } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";
import ChangePasswordView from "@/modules/iam/views/ChangePasswordView.vue";

const account = "00000000-0000-4000-8000-000000004200";
const task = "/approval/todo?taskId=00000000-0000-4000-8000-000000004201&focus=%E6%84%8F%E8%A7%81";
const search = { code: "search", name: "全文检索", routePath: "/search" };
const approval = { code: "approval", name: "待办", routePath: "/approval/todo" };
const user = (mustChangePassword: boolean, menus: CurrentUser["menus"]): CurrentUser => ({
  id: account, username: "合成账号", mustChangePassword, permissions: [], menus,
});

it("AC-IAM-001 强制改密后只恢复同一账号最新菜单仍能打开的原待办路径", async () => {
  const pinia = createPinia();
  setActivePinia(pinia);
  const auth = useAuthStore(pinia);
  const writes = vi.fn();
  let refreshed = user(false, [search, approval]);
  vi.stubGlobal("fetch", vi.fn(async (request: Request) => {
    const path = new URL(request.url).pathname;
    if (path === "/api/v1/iam/auth/change-password") {
      expect(request.method).toBe("POST");
      writes();
      return new Response(null, { status: 204 });
    }
    expect(path).toBe("/api/v1/iam/auth/me");
    return Response.json(refreshed);
  }));
  const submit = async (expected: string) => {
    const form = mount(ChangePasswordView, { global: { plugins: [pinia, router, ElementPlus] } });
    try {
      await form.get('[autocomplete="current-password"]').setValue("synthetic-old");
      for (const target of form.findAll('[autocomplete="new-password"]')) await target.setValue("synthetic-new");
      await form.get("form").trigger("submit");
      // 卸载 Router 最后一个挂载实例会重置 currentRoute，必须在视图仍挂载时核对。
      await vi.waitFor(() => expect(router.currentRoute.value.fullPath).toBe(expected));
    } finally {
      form.unmount();
    }
  };
  try {
    auth.setUser(user(true, [search, approval]));
    await router.push(task);
    expect(router.currentRoute.value.name).toBe("change-password");
    expect(router.currentRoute.value.query.redirect).toBe(task);
    for (const target of ["https://example.invalid/screen", "//example.invalid/screen",
      "/%61pproval/todo", "/login", "/change-password", "/not-a-registered-screen", [task]]) {
      expect(localWorkspaceRedirect(target)).toBeUndefined();
    }
    expect(writes).not.toHaveBeenCalled();
    await submit(task);
    expect(writes).toHaveBeenCalledTimes(1);

    await router.push("/");
    auth.setUser(user(true, [search, approval]));
    await router.push(task);
    expect(router.currentRoute.value.name).toBe("change-password");
    refreshed = user(false, [search]);
    await submit("/search");
    expect(router.hasRoute("approval-todo")).toBe(false);
    expect(writes).toHaveBeenCalledTimes(2);
  } finally {
    registerMenuRoutes([]);
    vi.unstubAllGlobals();
  }
});
