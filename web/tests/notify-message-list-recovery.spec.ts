import { mount } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import ElementPlus from "element-plus";
import { createPinia } from "pinia";
import { expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import { useAuthStore } from "@/app/stores/auth";
import MessageListView from "@/modules/notify/views/MessageListView.vue";

it("消息读取失败有原位重试，只有成功空页才显示暂无消息", async () => {
  let messageRequests = 0;
  const fetcher = vi.fn(async (request: Request) => {
    const { pathname, searchParams } = new URL(request.url);
    const json = (value: unknown, status = 200) => new Response(JSON.stringify(value), {
      status, headers: { "Content-Type": "application/json" },
    });
    if (pathname === "/api/v1/notify/prefs") return json([]);
    if (pathname === "/api/v1/notify/messages") {
      expect(request.method).toBe("GET");
      expect(searchParams.get("page")).toBe("1");
      expect(searchParams.get("size")).toBe("20");
      messageRequests++;
      if (messageRequests === 1) {
        return json({ items: [{ id: "old", title: "先前可见消息", body: "合成样例" }],
          total: 1, page: 1, size: 20 });
      }
      return messageRequests === 2
        ? json({ detail: "消息服务暂不可用" }, 503)
        : json({ items: [], total: 0, page: 1, size: 20 });
    }
    throw new Error(`未预期请求：${pathname}`);
  });
  vi.stubGlobal("fetch", fetcher);
  const router = createRouter({ history: createMemoryHistory(),
    routes: [{ path: "/", component: { render: () => null } }] });
  await router.push("/");
  const pinia = createPinia();
  useAuthStore(pinia).setUser({ id: "fixture", username: "notify-fixture", permissions: [] });
  const cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const view = mount(MessageListView, {
    global: { plugins: [pinia, router, ElementPlus, [VueQueryPlugin, { queryClient: cache }]] },
  });
  try {
    await vi.waitFor(() => expect(view.text()).toContain("先前可见消息"));
    await cache.invalidateQueries({ queryKey: ["notify", "messages"] });
    await vi.waitFor(() => expect(view.text()).toContain("读取消息失败：消息服务暂不可用"));
    expect(view.text()).not.toContain("暂无消息");
    expect(view.text()).not.toContain("共 0 条");
    expect(view.text()).not.toContain("先前可见消息");
    const retry = view.findAll("button").find((button) => button.text() === "重新读取消息");
    expect(retry).toBeDefined();
    await retry?.trigger("click");
    await vi.waitFor(() => expect(view.text()).toContain("暂无消息"));
    expect(view.text()).toContain("共 0 条");
    expect(view.text()).not.toContain("读取消息失败");
    expect(view.text()).not.toContain("先前可见消息");
    expect(messageRequests).toBe(3);
  } finally {
    view.unmount();
    cache.clear();
    vi.unstubAllGlobals();
  }
});
