import { mount } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia } from "pinia";
import ElementPlus from "element-plus";
import { expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import TodoListView from "@/modules/approval/views/TodoListView.vue";

it("QA-05 / WP-1.9：委托读取失败不显示空名单，重试后以服务端记录重新开放操作", async () => {
  const router = createRouter({
    history: createMemoryHistory(), routes: [{ path: "/approval/todo", name: "approval-todo", component: TodoListView }],
  });
  await router.push("/approval/todo");
  const cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  let next: "failure" | "row" | "waiting" | "empty" = "failure";
  let reread: Request | undefined;
  let release: ((response: Response) => void) | undefined;
  const reads = vi.fn();
  const writes = vi.fn();
  vi.stubGlobal("fetch", vi.fn(async (request: Request) => {
    const { pathname } = new URL(request.url);
    if (pathname === "/api/v1/approval/todo") return Response.json({ items: [], total: 0 });
    expect(pathname).toBe("/api/v1/approval/delegations");
    if (request.method !== "GET") writes(request.method);
    reads(next);
    if (next === "waiting") {
      reread = request;
      return new Promise<Response>((resolve) => { release = resolve; });
    }
    if (next === "failure") return Response.json({ detail: "合成故障" }, { status: 503 });
    return Response.json(next === "empty" ? [] : [{
      id: "6c4598a2-a839-4b61-b60b-094fb23c9c70",
      toUserId: "7177588a-dfbc-4ead-a5da-0679e34a015c",
      docTypes: ["EQUIP_CHANGE"], startAt: "2026-10-16T00:00:00Z", endAt: "2026-10-17T00:00:00Z",
      status: "ACTIVE", version: 3,
    }]);
  }));
  const app = mount(TodoListView, { global: { plugins: [router, createPinia(), ElementPlus, [VueQueryPlugin, { queryClient: cache }]] } });
  try {
    await app.get("#tab-delegations").trigger("click");
    const panel = app.get("#pane-delegations");
    await vi.waitFor(() => expect(panel.text()).toContain("委托读取失败"));
    expect(panel.text()).not.toContain("暂无审批委托");
    expect(panel.find(".el-table").exists()).toBe(false);
    expect(panel.findAll("button").some((b) => b.text() === "设置委托")).toBe(false);
    next = "row";
    await panel.findAll("button").find((b) => b.text() === "重试读取")!.trigger("click");
    await vi.waitFor(() => expect(panel.text()).toContain("EQUIP_CHANGE"));
    expect(panel.text()).toContain("修改");
    expect(panel.text()).toContain("设置委托");
    expect(panel.text()).not.toContain("委托读取失败");

    next = "waiting";
    const previous = cache.invalidateQueries({ queryKey: ["approval", "delegations"] });
    await vi.waitFor(() => expect(reread).toBeDefined());
    expect(panel.text()).toContain("正在读取审批委托");
    expect(panel.text()).not.toContain("EQUIP_CHANGE");

    next = "empty";
    await cache.invalidateQueries({ queryKey: ["approval", "delegations"] });
    await vi.waitFor(() => expect(panel.text()).toContain("暂无审批委托"));
    expect(panel.text()).not.toContain("EQUIP_CHANGE");
    expect(panel.text()).toContain("设置委托");
    expect(reread?.signal.aborted).toBe(true);
    release!(Response.json([{ id: "old", docTypes: ["过时结果"] }]));
    await previous;
    expect(panel.text()).not.toContain("过时结果");
    expect(reads.mock.calls).toEqual([["failure"], ["row"], ["waiting"], ["empty"]]);
    expect(writes).not.toHaveBeenCalled();
  } finally {
    release?.(Response.json([]));
    app.unmount();
    cache.clear();
    vi.unstubAllGlobals();
  }
});
