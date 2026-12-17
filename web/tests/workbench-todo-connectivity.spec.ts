import { mount } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia } from "pinia";
import ElementPlus from "element-plus";
import { expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import WorkbenchView from "@/modules/workbench/WorkbenchView.vue";

it("QA-05 W2：断线清旧待办，重连两源独立复读；单源失败不吞另一源，迟到回应不起效", async () => {
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/", component: WorkbenchView }] });
  await router.push("/");
  const cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const approval = (name: string) => Response.json({
    items: [{ id: "a1", docId: "synthetic", docTitle: name, docType: "EQUIP_CHANGE" }], total: 1,
  });
  const lifecycle = (title: string) => Response.json([{ docId: "l1", docType: "EQUIP_CHANGE", title }]);
  let approvalReads = 0, lifecycleReads = 0;
  const pending: Array<{ signal: AbortSignal; deliver: (response: Response) => void }> = [];
  vi.stubGlobal("fetch", vi.fn(async (req: Request) => {
    const { pathname, searchParams } = new URL(req.url);
    expect(req.method).toBe("GET");
    if (pathname === "/api/v1/notify/messages") return Response.json({ items: [], total: 0, page: 1, size: 10 });
    if (pathname === "/api/v1/lifecycle/todos") {
      expect(searchParams.get("limit")).toBe("20");
      return lifecycle(++lifecycleReads === 1 ? "旧生命周期任务" : "新生命周期任务");
    }
    expect(pathname).toBe("/api/v1/approval/todo");
    if (++approvalReads === 1) return approval("旧审批任务");
    if (approvalReads === 2) return new Promise<Response>((deliver) => pending.push({ signal: req.signal, deliver }));
    if (approvalReads === 3) return Response.json({ detail: "合成审批来源失败" }, { status: 503 });
    return approval("新审批任务");
  }));
  const view = mount(WorkbenchView, { global: { plugins: [router, createPinia(), ElementPlus, [VueQueryPlugin, { queryClient: cache }]] } });
  const panel = () => view.findAll("section.page-list").find((part) => part.find("h2").text() === "我的待办")!;
  try {
    await vi.waitFor(() => expect(panel().text()).toContain("旧生命周期任务"));
    expect(panel().text()).toContain("旧审批任务");
    void cache.invalidateQueries({ queryKey: ["approval", "todo"] });
    await vi.waitFor(() => expect(pending).toHaveLength(1));
    window.dispatchEvent(new Event("offline"));
    await vi.waitFor(() => expect(panel().text()).toContain("尚未核对当前待办"));
    expect(panel().text()).not.toContain("旧生命周期任务");
    expect(panel().find('[aria-label="当前用户待办"]').exists()).toBe(false);
    expect(panel().text()).not.toContain("当前没有平台待办");
    expect(pending[0]!.signal.aborted).toBe(true);

    window.dispatchEvent(new Event("online"));
    await vi.waitFor(() => expect(panel().text()).toContain("新生命周期任务"));
    await vi.waitFor(() => expect(panel().text()).toContain("审批待办：合成审批来源失败"));
    pending[0]!.deliver(approval("迟到旧审批"));
    expect(panel().text()).not.toContain("迟到旧审批");
    expect(panel().text()).not.toContain("当前没有平台待办");
    await panel().findAll("button").find((button) => button.text() === "重试审批待办")!.trigger("click");
    await vi.waitFor(() => expect(panel().text()).toContain("新审批任务"));
    expect(panel().text()).toContain("新生命周期任务");
    expect([approvalReads, lifecycleReads]).toEqual([4, 2]);
  } finally {
    view.unmount();
    pending.forEach(({ deliver }) => deliver(approval("尾部")));
    cache.clear();
    window.dispatchEvent(new Event("online"));
    vi.unstubAllGlobals();
  }
});
