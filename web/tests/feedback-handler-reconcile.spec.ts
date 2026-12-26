import { flushPromises, mount } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia } from "pinia";
import ElementPlus, { ElTable } from "element-plus";
import { expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import { useAuthStore } from "@/app/stores/auth";
import OpsConsoleView from "@/modules/ops/views/OpsConsoleView.vue";

it("Q-199：先读本人有权处理的反馈；冲突只刷新同一编号，不重放写入或丢失草稿", async () => {
  const cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/ops", component: OpsConsoleView }] });
  await router.push("/ops");
  const pinia = createPinia();
  useAuthStore(pinia).setUser({ id: "handler", permissions: ["ops:feedback:handle"] });
  const a = "c2fc5e59-dc23-4c85-9f39-e408a29be313";
  const b = "dce15032-44ae-4e1d-ac8d-0583635bc2e8";
  const rowA = { id: a, version: 0, description: "旧列表首条", availableActions: [] };
  const rowB = { id: b, version: 0, description: "旧列表第二条", availableActions: [{ code: "accept", label: "受理" }] };
  let late: { req: Request; release: (response: Response) => void } | undefined;
  const writes: Array<{ id: string; body: unknown }> = [];
  let version = 7;
  const details: string[] = [];
  const app = (() => {
    vi.stubGlobal("fetch", vi.fn(async (req: Request) => {
      const url = new URL(req.url);
      const base = "/api/v1/ops/feedback";
      if (url.pathname === base) return Response.json([rowA, rowB]);
      if (req.method === "GET" && url.pathname === base + "/" + a) {
        details.push(a);
        return new Promise<Response>((release) => { late = { req, release }; });
      }
      if (req.method === "GET" && url.pathname === base + "/" + b) {
        details.push(b);
        return Response.json({ ...rowB, version, description: "当前反馈正文", status: version === 7 ? "NEW" : "ACCEPTED",
          resolution: version === 7 ? "" : "其他运营员已受理", availableActions: version === 7 ? rowB.availableActions : [{ code: "resolve", label: "解决" }] });
      }
      if (req.method === "POST" && url.pathname === base + "/" + b + "/actions/accept") {
        writes.push({ id: b, body: JSON.parse(await req.text()) });
        version = 8;
        return Response.json({ detail: "运维记录状态不允许此动作", code: "OPS-004" }, { status: 409 });
      }
      if (req.method === "POST" && url.pathname === base + "/" + b + "/actions/resolve") {
        writes.push({ id: b, body: JSON.parse(await req.text()) });
        return Response.json({ detail: "合成结论校验失败" }, { status: 422 });
      }
      throw new Error("未登记的请求：" + req.method + " " + url.pathname);
    }));
    return mount(OpsConsoleView, { global: { plugins: [router, pinia, ElementPlus, [VueQueryPlugin, { queryClient: cache }]] } });
  })();
  const dialog = () => app.get('[role="dialog"]');
  try {
    await vi.waitFor(() => expect(app.text()).toContain(rowA.description));
    app.getComponent(ElTable).vm.$emit("row-click", rowA);
    await vi.waitFor(() => expect(late).toBeDefined());
    app.getComponent(ElTable).vm.$emit("row-click", rowB);
    await vi.waitFor(() => expect(dialog().text()).toContain("当前反馈正文"));
    expect(late?.req.signal.aborted).toBe(true);
    late!.release(Response.json({ ...rowA, description: "迟到的详情" }));
    await flushPromises();
    expect(dialog().text()).not.toContain("迟到的详情");
    expect(dialog().text()).not.toContain(rowB.description);
    await dialog().get('textarea[aria-label="处理结论"]').setValue("本次未提交的草稿");
    await dialog().findAll("button").find((b) => b.text() === "受理")!.trigger("click");
    await vi.waitFor(() => expect(dialog().text()).toContain("解决"));
    expect(dialog().text()).toContain("请核对");
    expect(dialog().text()).not.toContain("受理");
    expect(dialog().get<HTMLTextAreaElement>('textarea[aria-label="处理结论"]').element.value).toBe("本次未提交的草稿");
    expect(details).toEqual([a, b, b]);
    expect(writes).toEqual([{ id: b, body: { version: 7, resolution: "本次未提交的草稿" } }]);
    await dialog().findAll("button").find((b) => b.text() === "解决")!.trigger("click");
    await vi.waitFor(() => expect(dialog().text()).toContain("合成结论校验失败"));
    expect(dialog().text()).not.toContain("请重新读取反馈");
    expect(dialog().get<HTMLTextAreaElement>('textarea[aria-label="处理结论"]').element.value).toBe("本次未提交的草稿");
    expect(writes).toHaveLength(2);
    expect(writes[1]).toEqual({ id: b, body: { version: 8, resolution: "本次未提交的草稿" } });
    expect(details).toEqual([a, b, b]);
  } finally {
    late?.release(Response.json(rowA));
    app.unmount();
    cache.clear();
    vi.unstubAllGlobals();
  }
});
