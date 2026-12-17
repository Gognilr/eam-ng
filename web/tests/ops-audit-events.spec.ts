import { flushPromises, mount } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia } from "pinia";
import ElementPlus from "element-plus";
import { expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import { useAuthStore } from "@/app/stores/auth";
import OpsConsoleView from "@/modules/ops/views/OpsConsoleView.vue";

it("QA-05：审计权限才允许读取，只保存安全结构字段，服务端翻页和撤权不显示旧事件", async () => {
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/ops", component: OpsConsoleView }] });
  await router.push("/ops");
  const pinia = createPinia();
  const auth = useAuthStore(pinia);
  const setPermission = (allowed: boolean) => auth.setUser({
    id: "00000000-0000-4000-8000-000000002001", permissions: allowed ? ["sys:audit:view"] : [],
  });
  const cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const next = vi.fn();
  vi.stubGlobal("fetch", vi.fn(async (req: Request) => {
    const url = new URL(req.url);
    expect(req.method + " " + url.pathname).toBe("GET /api/v1/audit/logs");
    expect(url.searchParams.get("size")).toBe("20");
    const page = Number(url.searchParams.get("page"));
    next(page);
    return Response.json({
      items: [{
        loggedAt: "2026-12-01T01:00:00Z", moduleCode: "asset", category: "BUSINESS",
        action: page === 1 ? "asset.equipment.status" : "asset.class.change",
        summary: "不留原文", detail: { sample: "不留明细" }, ip: "不留网络地址",
        operatorName: "不留操作者", docId: "不留对象ID", hash: "不留摘要散列",
      }, ...(page === 1 ? [
        { loggedAt: "2026-12-01T00:00:00Z", moduleCode: "iam", category: "SECURITY", action: "iam.user.card.credential" },
        { loggedAt: "2026-12-01T00:00:00Z", moduleCode: "schedule", category: "OPERATION", action: "SCHEDULE_SET_NEXT_DUE" },
        { loggedAt: "2026-12-01T00:00:00Z", moduleCode: "feature", category: "CONFIG", action: "MODULE_DISABLE" },
        { loggedAt: "2026-12-01T00:00:00Z", moduleCode: "asset", category: "BUSINESS", action: "equipment.update" },
        { loggedAt: "2026-12-01T00:00:00Z", moduleCode: "asset", category: "UnknownCategory", action: "UNRECOGNIZED_RAW_ACTION" },
      ] : [])],
      page, size: 20, total: 21,
    });
  }));
  setPermission(false);
  const view = mount(OpsConsoleView, { global: { plugins: [pinia, router, ElementPlus, [VueQueryPlugin, { queryClient: cache }]] } });
  try {
    await flushPromises();
    expect(view.find("#tab-audit").exists()).toBe(false);
    expect(next).not.toHaveBeenCalled();
    setPermission(true);
    await vi.waitFor(() => expect(view.find("#tab-audit").exists()).toBe(true));
    expect(next).not.toHaveBeenCalled();
    await view.get("#tab-audit").trigger("click");
    await vi.waitFor(() => expect(view.text()).toContain("asset.equipment.status"));
    expect(view.text()).toContain("2026-12-01 09:00");
    expect(view.text()).toContain("安全");
    expect(view.text()).toContain("运维操作");
    expect(view.text()).toContain("iam.user.card.credential");
    expect(view.text()).toContain("SCHEDULE_SET_NEXT_DUE");
    expect(view.text()).toContain("MODULE_DISABLE");
    expect(view.text()).toContain("equipment.update");
    const cached = JSON.stringify(cache.getQueriesData({ queryKey: ["ops", "audit-events"] }));
    for (const omitted of ["不留", "UNRECOGNIZED_RAW_ACTION", "UnknownCategory"]) {
      expect(view.text()).not.toContain(omitted);
      expect(cached).not.toContain(omitted);
    }
    await view.get('#pane-audit [aria-label="下一页"]').trigger("click");
    await vi.waitFor(() => expect(view.text()).toContain("asset.class.change"));
    expect(view.text()).not.toContain("asset.equipment.status");
    expect(next.mock.calls).toEqual([[1], [2]]);
    setPermission(false);
    await vi.waitFor(() => expect(view.find("#tab-audit").exists()).toBe(false));
    expect(view.text()).not.toContain("asset.class.change");
    expect(next.mock.calls).toEqual([[1], [2]]);
  } finally {
    view.unmount();
    cache.clear();
    vi.unstubAllGlobals();
  }
});
