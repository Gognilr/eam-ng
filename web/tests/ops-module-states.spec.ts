import { flushPromises, mount } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia } from "pinia";
import ElementPlus from "element-plus";
import { expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import { useAuthStore } from "@/app/stores/auth";
import OpsConsoleView from "@/modules/ops/views/OpsConsoleView.vue";

it("已有模块查看权才查询配置状态，读取失败和撤权不显示上一次结果，不提供启停动作", async () => {
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/ops", component: OpsConsoleView }] });
  await router.push("/ops");
  const pinia = createPinia();
  const auth = useAuthStore(pinia);
  const id = "00000000-0000-4000-8000-000000002010";
  const setPermissions = (permissions: string[]) => auth.setUser({ id, permissions });
  const cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  let response: "valid" | "denied" = "valid";
  const requests = vi.fn();
  vi.stubGlobal("fetch", vi.fn(async (req: Request) => {
    const url = new URL(req.url);
    expect(req.method + " " + url.pathname).toBe("GET /api/v1/feature/modules");
    requests();
    if (response === "denied") return Response.json({ detail: "不留请求错误细节" }, { status: 403 });
    return Response.json([
      { code: "asset", name: "虚构设备子系统", enabled: true, toggleable: false, changedAt: "2026-12-01T01:00:00Z", changedBy: "不留操作人" },
      { code: "asset-extra", parentCode: "asset", name: "虚构已关闭模块", enabled: false, toggleable: true, degradationNote: "不留原始说明" },
    ]);
  }));
  setPermissions(["ops:module:toggle"]);
  const view = mount(OpsConsoleView, { global: { plugins: [pinia, router, ElementPlus, [VueQueryPlugin, { queryClient: cache }]] } });
  try {
    await flushPromises();
    expect(view.find("#tab-module-states").exists()).toBe(false);
    expect(requests).not.toHaveBeenCalled();
    setPermissions(["ops:module:view"]);
    await vi.waitFor(() => expect(view.find("#tab-module-states").exists()).toBe(true));
    expect(requests).not.toHaveBeenCalled();
    await view.get("#tab-module-states").trigger("click");
    await vi.waitFor(() => expect(view.text()).toContain("虚构已关闭模块"));
    const text = view.get("#pane-module-states").text();
    expect(text).toContain("已启用");
    expect(text).toContain("已停用");
    expect(text).toContain("2026-12-01 09:00");
    expect(text).not.toContain("不留");
    expect(text).toContain("不代表服务健康");
    expect(JSON.stringify(cache.getQueriesData({ queryKey: ["ops", "module-states"] }))).not.toContain("不留");
    expect(requests).toHaveBeenCalledTimes(1);
    expect(view.findAll("#pane-module-states button").map((b) => b.text())).toEqual(["刷新模块状态"]);
    response = "denied";
    await view.get("#pane-module-states button").trigger("click");
    await vi.waitFor(() => expect(view.text()).toContain("模块状态未能确认"));
    expect(view.text()).not.toContain("虚构已关闭模块");
    expect(view.text()).not.toContain("不留");
    expect(requests).toHaveBeenCalledTimes(2);
    setPermissions([]);
    await vi.waitFor(() => expect(view.find("#tab-module-states").exists()).toBe(false));
    expect(requests).toHaveBeenCalledTimes(2);
  } finally {
    view.unmount();
    cache.clear();
    vi.unstubAllGlobals();
  }
});
