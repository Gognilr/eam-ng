import { mount } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia } from "pinia";
import ElementPlus from "element-plus";
import { expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import WorkbenchView from "@/modules/workbench/WorkbenchView.vue";

it("W01：重取和掉线时隐藏旧正文及未读状态，重连只显示本轮服务端回执", async () => {
  const cache = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: 60_000 } } });
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/", component: WorkbenchView }] });
  await router.push("/");
  const mailbox = (title: string, read = false) => Response.json({ page: 1, size: 10, total: 1,
    items: [{ id: "synthetic", title, body: title + "正文", readAt: read ? "2026-01-01T00:00:00Z" : null }] });
  let count = 0;
  const pending: Array<{ req: Request; deliver: (r: Response) => void }> = [];
  vi.stubGlobal("fetch", vi.fn(async (req: Request) => {
    const path = new URL(req.url).pathname;
    if (path === "/api/v1/lifecycle/todos") return Response.json([]);
    if (path === "/api/v1/approval/todo") return Response.json({ items: [], total: 0 });
    expect(path).toBe("/api/v1/notify/messages");
    if (++count === 1) return mailbox("合成旧消息");
    return new Promise<Response>((deliver) => pending.push({ req, deliver }));
  }));
  const wrapper = mount(WorkbenchView, { global: { plugins: [router, createPinia(), ElementPlus, [VueQueryPlugin, { queryClient: cache }]] } });
  const panel = wrapper.findAll("section.page-list").find((p) => p.find("h2").text() === "站内消息")!;
  try {
    await vi.waitFor(() => expect(panel.text()).toContain("合成旧消息正文"));
    expect(panel.text()).toContain("未读");
    await panel.get("button").trigger("click");
    await vi.waitFor(() => expect(pending.length).toBe(1));
    expect(panel.text()).not.toContain("合成旧消息");
    window.dispatchEvent(new Event("offline"));
    await vi.waitFor(() => expect(panel.text()).toContain("网络已断开"));
    expect(panel.text()).not.toContain("当前没有站内消息");
    expect(panel.text()).not.toContain("未读");
    window.dispatchEvent(new Event("online"));
    await vi.waitFor(() => expect(pending.length).toBe(2));
    expect(pending[0]!.req.signal.aborted).toBe(true);
    pending[0]!.deliver(mailbox("断开前的迟到响应"));
    expect(panel.text()).not.toContain("迟到响应");
    expect(panel.text()).not.toContain("当前没有站内消息");
    pending[1]!.deliver(mailbox("合成新消息", true));
    await vi.waitFor(() => expect(panel.text()).toContain("合成新消息正文"));
    expect(panel.text()).not.toContain("未读");
    expect(count).toBe(3);
  } finally {
    for (const request of pending) request.deliver(mailbox("结束"));
    wrapper.unmount();
    cache.clear();
    vi.unstubAllGlobals();
  }
});
