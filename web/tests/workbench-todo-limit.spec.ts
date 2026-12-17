import { mount } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia } from "pinia";
import ElementPlus from "element-plus";
import { expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import WorkbenchView from "@/modules/workbench/WorkbenchView.vue";

it("QA-05：满额的生命周期待办不是总数，按需读取 40/60 条且不重读其他来源", async () => {
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/", component: WorkbenchView }] });
  await router.push("/");
  const cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const calls = { lifecycle: [] as number[], approval: 0, notices: 0 };
  const rows = Array.from({ length: 65 }, (_, i) => ({
    docId: "T" + (i + 1), docType: "EQUIP_CHANGE", title: "合成退回待办第" + (i + 1) + "条",
  }));
  vi.stubGlobal("fetch", vi.fn(async (req: Request) => {
    const url = new URL(req.url);
    expect(req.method).toBe("GET");
    if (url.pathname === "/api/v1/approval/todo") {
      calls.approval++;
      return Response.json({
        items: [{ id: "A1", docTitle: "优先审批", dueAt: "2026-12-17T01:00:00Z" }], total: 1,
      });
    }
    if (url.pathname === "/api/v1/notify/messages") {
      calls.notices++;
      return Response.json({ items: [], total: 0, page: 1, size: 10 });
    }
    expect(url.pathname).toBe("/api/v1/lifecycle/todos");
    const limit = Number(url.searchParams.get("limit"));
    calls.lifecycle.push(limit);
    return Response.json(rows.slice(0, limit));
  }));
  const view = mount(WorkbenchView, { global: { plugins: [router, createPinia(), ElementPlus, [VueQueryPlugin, { queryClient: cache }]] } });
  const panel = () => view.findAll("section.page-list").find((part) => part.find("h2").text() === "我的待办")!;
  const more = () => panel().findAll("button").find((button) => button.text() === "读取更多生命周期待办");
  try {
    await vi.waitFor(() => expect(panel().text()).toContain("合成退回待办第20条"));
    expect(panel().text()).not.toContain("合成退回待办第21条");
    expect(panel().text()).toContain("已读取 20 条，可能还有更多");
    expect(panel().text()).toContain("已读取 21 项");
    expect(calls.lifecycle).toEqual([20]);
    expect(panel().get("ul.todo-list li").text()).toContain("优先审批");
    await more()!.trigger("click");
    await vi.waitFor(() => expect(panel().text()).toContain("合成退回待办第40条"));
    expect(panel().text()).not.toContain("合成退回待办第41条");
    await more()!.trigger("click");
    await vi.waitFor(() => expect(panel().text()).toContain("合成退回待办第60条"));
    expect(panel().text()).not.toContain("合成退回待办第61条");
    expect(panel().text()).toContain("已读取 60 条，可能还有更多");
    expect(panel().text()).toContain("已读取 61 项");
    expect(more()).toBeUndefined();
    expect(calls).toEqual({ lifecycle: [20, 40, 60], approval: 1, notices: 1 });
  } finally {
    view.unmount();
    cache.clear();
    vi.unstubAllGlobals();
  }
});
