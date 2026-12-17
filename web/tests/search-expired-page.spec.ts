import { mount, flushPromises } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia } from "pinia";
import ElementPlus from "element-plus";
import { expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import SearchView from "@/modules/search/views/SearchView.vue";

it("QA-05：结果页因范围变化而消失时可显式回到首页，失败可重试，已提交词不被输入稿替代", async () => {
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/search", name: "search", component: SearchView }] });
  await router.push("/search?types=EQUIPMENT");
  const cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const requests: Array<{ q: string | null; types: string | null; page: string | null }> = [];
  let available = 25;
  let fail = true;
  vi.stubGlobal("fetch", vi.fn(async (req: Request) => {
    const url = new URL(req.url);
    expect(req.method + " " + url.pathname).toBe("GET /api/v1/search");
    const q = url.searchParams.get("q"), types = url.searchParams.get("types"), page = url.searchParams.get("page");
    requests.push({ q, types, page });
    if (page === "1" && fail) return Response.json({ detail: "合成失败" }, { status: 503 });
    const index = Number(page);
    const item = { title: "有权设备", docId: "synthetic-asset", docType: "EQUIPMENT" };
    return Response.json({ page: index, size: 20, total: available, items: index * 20 < available ? [item] : [] });
  }));
  const wrapper = mount(SearchView, { global: { plugins: [createPinia(), router, ElementPlus, [VueQueryPlugin, { queryClient: cache }]] } });
  const field = wrapper.get<HTMLInputElement>('[aria-label="检索词"]');
  const submit = () => wrapper.get("form").trigger("submit");
  const click = async (label: string) => {
    const button = wrapper.findAll("button").find((entry) => entry.text() === label);
    expect(button, label).toBeDefined();
    await button!.trigger("click");
  };
  try {
    await field.setValue("已提交甲");
    await submit();
    await vi.waitFor(() => expect(wrapper.text()).toContain("可访问结果 25"));
    await field.setValue("输入稿乙");
    await wrapper.get('[aria-label="下一页"]').trigger("click");
    await vi.waitFor(() => expect(wrapper.text()).toContain("检索失败"));
    expect(wrapper.text()).not.toContain("没有可访问的匹配结果");
    expect(wrapper.text()).not.toContain("返回第一页");

    fail = false;
    available = 5;
    await click("重试当前检索");
    await vi.waitFor(() => expect(wrapper.text()).toContain("本页已超出当前有权结果的范围"));
    expect(wrapper.text()).toContain("可访问结果 5");
    expect(wrapper.text()).not.toContain("没有可访问的匹配结果");
    await flushPromises();
    expect(requests.map((request) => request.page)).toEqual(["0", "1", "1"]);
    await click("返回第一页");
    await vi.waitFor(() => expect(wrapper.get("tbody td").text()).toBe("有权设备"));
    expect(field.element.value).toBe("输入稿乙");
    expect(requests.map((request) => request.page)).toEqual(["0", "1", "1", "0"]);
    expect(requests.every(({ q, types }) => q === "已提交甲" && types === "EQUIPMENT")).toBe(true);
  } finally {
    wrapper.unmount();
    cache.clear();
    vi.unstubAllGlobals();
  }
});
