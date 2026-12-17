import { mount, flushPromises } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia } from "pinia";
import ElementPlus from "element-plus";
import { expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter, RouterView } from "vue-router";
import SearchView from "@/modules/search/views/SearchView.vue";

it("W02：侧栏全文检索与台账设备检索切换，不复用旧结果，前进后退各自恢复草稿和已提交页", async () => {
  const router = createRouter({ history: createMemoryHistory(), routes: [{ name: "search", path: "/search", component: SearchView }] });
  const cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  await router.push("/search?types=EQUIPMENT");
  let inFlight: Request | undefined;
  let finish: ((r: Response) => void) | undefined;
  let once = true;
  const result = (title: string, page = 0) => Response.json({ items: [{ title, docId: "fixture" }], page, size: 20, total: 29 });
  vi.stubGlobal("fetch", vi.fn(async (req: Request) => {
    const url = new URL(req.url);
    expect(url.pathname).toBe("/api/v1/search");
    const q = url.searchParams.get("q");
    const types = url.searchParams.get("types");
    const page = Number(url.searchParams.get("page"));
    if (types === "EQUIPMENT" && q === "设备已提交" && page === 1 && once) {
      once = false;
      inFlight = req;
      return new Promise<Response>((resolve) => { finish = resolve; });
    }
    return result((types ?? "全部") + "/" + q + "/" + page, page);
  }));
  const app = mount(RouterView, { global: { plugins: [router, createPinia(), ElementPlus, [VueQueryPlugin, { queryClient: cache }]] } });
  const types = () => app.get<HTMLInputElement>('input[aria-label="单据类型"]');
  const term = () => app.get<HTMLInputElement>('input[aria-label="检索词"]');
  try {
    await flushPromises();
    expect(types().element.value).toBe("EQUIPMENT");
    await term().setValue("设备已提交");
    await app.get("form").trigger("submit");
    await vi.waitFor(() => expect(app.text()).toContain("EQUIPMENT/设备已提交/0"));
    await app.get('[aria-label="下一页"]').trigger("click");
    await vi.waitFor(() => expect(inFlight).toBeDefined());
    await term().setValue("设备草稿");
    await router.push("/search");
    await vi.waitFor(() => expect(types().element.value).toBe(""));
    expect(term().element.value).toBe("");
    expect(inFlight?.signal.aborted).toBe(true);
    finish!(result("旧的迟到结果", 1));
    await term().setValue("全部已提交");
    await app.get("form").trigger("submit");
    await vi.waitFor(() => expect(app.text()).toContain("全部/全部已提交/0"));
    expect(app.text()).not.toContain("旧的迟到结果");
    await term().setValue("全部草稿");
    router.back();
    await vi.waitFor(() => expect(app.text()).toContain("EQUIPMENT/设备已提交/1"));
    expect(term().element.value).toBe("设备草稿");
    router.forward();
    await vi.waitFor(() => expect(app.text()).toContain("全部/全部已提交/0"));
    expect(term().element.value).toBe("全部草稿");
    expect(router.currentRoute.value.fullPath).toBe("/search");
  } finally {
    finish?.(result("已结束"));
    app.unmount();
    cache.clear();
    vi.unstubAllGlobals();
  }
});
