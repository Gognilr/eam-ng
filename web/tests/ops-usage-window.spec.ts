import { mount, flushPromises } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia } from "pinia";
import ElementPlus, { ElDatePicker } from "element-plus";
import { expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import { useAuthStore } from "@/app/stores/auth";
import OpsConsoleView from "@/modules/ops/views/OpsConsoleView.vue";

it("Q-201：北京时间左闭右开，允许恰好 366 天而拒绝空区间和 367 天", async () => {
  const cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/ops", component: OpsConsoleView }] });
  await router.push("/ops");
  const pinia = createPinia();
  useAuthStore(pinia).setUser({ id: "operator", permissions: ["ops:usage:view"] });
  const reads: { from: string | null; to: string | null }[] = [];
  vi.stubGlobal("fetch", vi.fn(async (req: Request) => {
    const url = new URL(req.url);
    expect(req.method + " " + url.pathname).toBe("GET /api/v1/ops/usage");
    const from = url.searchParams.get("from"), to = url.searchParams.get("to");
    reads.push({ from, to });
    return Response.json({ from, to, login: { activeUsers: 5, loggedInUsers: 3, loginRate: 0.6 }, operations: [] });
  }));
  const app = mount(OpsConsoleView, { global: { plugins: [router, pinia, ElementPlus, [VueQueryPlugin, { queryClient: cache }]] } });
  try {
    await app.get("#tab-usage").trigger("click");
    const pane = app.get("#pane-usage");
    const request = async (from: string, to: string) => {
      pane.getComponent(ElDatePicker).vm.$emit("update:modelValue", [from, to]);
      await pane.findAll("button").find((b) => b.text() === "查询")!.trigger("click");
    };
    await request("2024-01-01", "2025-01-01");
    await vi.waitFor(() => expect(reads).toEqual([{ from: "2023-12-31T16:00:00.000Z", to: "2024-12-31T16:00:00.000Z" }]));
    await vi.waitFor(() => expect(pane.text()).toContain("2024-01-01 00:00"));
    expect(pane.text()).toContain("2025-01-01 00:00");
    expect(pane.text()).toContain("不含结束");
    await request("2024-01-01", "2025-01-02");
    await vi.waitFor(() => expect(pane.text()).toContain("不能超过 366 天"));
    await request("2024-01-01", "2024-01-01");
    await vi.waitFor(() => expect(pane.text()).toContain("结束日期必须晚于开始日期"));
    await flushPromises();
    expect(reads).toHaveLength(1);
  } finally {
    app.unmount();
    cache.clear();
    vi.unstubAllGlobals();
  }
});
