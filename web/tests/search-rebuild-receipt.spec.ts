import { mount } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia } from "pinia";
import ElementPlus from "element-plus";
import { expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import { useAuthStore } from "@/app/stores/auth";
import SearchView from "@/modules/search/views/SearchView.vue";

it("QA-07：202 不是重建完成；请求失败仅重读原任务，成功前不会重复 POST", async () => {
  const id = "00000000-0000-4000-8000-000000000701";
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/search", name: "search", component: SearchView }] });
  await router.push("/search");
  const pinia = createPinia();
  const auth = useAuthStore(pinia);
  auth.setUser({ id: "00000000-0000-4000-8000-000000000702", permissions: ["sys:search:admin"] });
  const cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const requests: string[] = [];
  let result = "error";
  vi.stubGlobal("fetch", vi.fn(async (req: Request) => {
    const path = new URL(req.url).pathname;
    requests.push(req.method + " " + path);
    if (req.method === "POST" && path === "/api/v1/search/admin/rebuild") {
      return Response.json({ id, status: "RUNNING" }, { status: 202 });
    }
    expect(req.method + " " + path).toBe("GET /api/v1/search/admin/rebuilds/" + id);
    if (result === "error") return Response.json({ detail: "合成状态读取失败" }, { status: 503 });
    if (result === "done") return Response.json({ id, status: "DONE", indexedCount: 67 });
    return Response.json({ id, status: "RUNNING" });
  }));
  const view = mount(SearchView, { global: { plugins: [pinia, router, ElementPlus, [VueQueryPlugin, { queryClient: cache }]] } });
  const button = (label: string) => view.findAll<HTMLButtonElement>("button").find((entry) => entry.text() === label)!;
  try {
    await button("重建索引").trigger("click");
    await vi.waitFor(() => expect(requests).toContain("GET /api/v1/search/admin/rebuilds/" + id));
    expect(button("重建索引").element.disabled).toBe(true);
    expect(view.text()).toContain("重建状态暂未确认");
    expect(view.text()).not.toContain("重建完成");
    await button("重建索引").trigger("click");
    expect(requests.filter((request) => request.startsWith("POST"))).toHaveLength(1);

    result = "running";
    await button("重读本次重建状态").trigger("click");
    await vi.waitFor(() => expect(view.text()).toContain("索引正在重建"));
    expect(button("重建索引").element.disabled).toBe(true);

    result = "done";
    await cache.invalidateQueries({ queryKey: ["search-rebuild"] });
    await vi.waitFor(() => expect(view.text()).toContain("重建完成：67 条索引记录"));
    expect(button("重建索引").element.disabled).toBe(false);
    const count = requests.length;
    auth.setUser({ id: "00000000-0000-4000-8000-000000000702", permissions: [] });
    await vi.waitFor(() => expect(view.text()).not.toContain("重建完成"));
    await cache.invalidateQueries({ queryKey: ["search-rebuild"] });
    expect(requests).toHaveLength(count);
    expect(requests.filter((request) => request.startsWith("POST"))).toHaveLength(1);
  } finally {
    view.unmount();
    cache.clear();
    vi.unstubAllGlobals();
  }
});
