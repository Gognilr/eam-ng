import { mount } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin, onlineManager } from "@tanstack/vue-query";
import { createMemoryHistory, createRouter } from "vue-router";
import { createPinia } from "pinia";
import ElementPlus from "element-plus";
import { expect, it, vi } from "vitest";
import { useAuthStore } from "@/app/stores/auth";
import TemplateDesignerView from "@/modules/attr/views/TemplateDesignerView.vue";

it("AC-ATTR-007：已有模板离线读取不显示新建表单，重连只保存该模板的当前草稿", async () => {
  const a = { id: "template-a", code: "TYPE_A", name: "合成模板甲", targetKind: "EQUIP_CLASS" };
  const b = { id: "template-b", code: "TYPE_B", name: "合成模板乙", targetKind: "EQUIP_CLASS" };
  const draft = { id: "version-b", templateId: b.id, version: 7, versionNo: 2, status: "DRAFT",
    definition: { fields: [], groups: [], subtables: [], recordTypes: [] } };
  const requests: string[] = [];
  const writes: Array<{ path: string; method: string; body: { version?: number } }> = [];
  onlineManager.setOnline(true);
  vi.stubGlobal("fetch", vi.fn(async (req: Request) => {
    const path = new URL(req.url).pathname;
    requests.push(req.method + " " + path);
    if (req.method !== "GET") {
      writes.push({ path, method: req.method, body: JSON.parse(await req.text()) });
      return Response.json({ ...draft, version: 8 });
    }
    if (path === "/api/v1/config/dicts") return Response.json([]);
    if (path === "/api/v1/attr/templates") return Response.json([a, b]);
    if (path.endsWith("/" + a.id)) return Response.json({ ...a, versions: [] });
    if (path.endsWith("/" + b.id)) return Response.json({ ...b, versions: [draft] });
    throw new Error("未登记的请求：" + path);
  }));
  const cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const pinia = createPinia();
  useAuthStore(pinia).setUser({ id: "editor", permissions: ["sys:attr:edit"] });
  const app = mount(TemplateDesignerView, { global: { plugins: [pinia, createRouter({ history: createMemoryHistory(), routes: [{ path: "/", component: { template: "<div />" } }] }), ElementPlus, [VueQueryPlugin, { queryClient: cache }]] } });
  const editor = () => app.get("main");
  try {
    await vi.waitFor(() => expect(editor().text()).toContain(a.name));
    onlineManager.setOnline(false);
    await app.findAll("button.template-row").find((button) => button.text().includes(b.name))!.trigger("click");
    await vi.waitFor(() => expect(editor().text()).toContain("网络已断开"));
    expect(editor().text()).not.toContain("新建属性模板");
    expect(editor().text()).not.toContain("保存草稿");
    expect(requests).not.toContain("GET /api/v1/attr/templates/template-b");
    expect(writes).toEqual([]);
    onlineManager.setOnline(true);
    await vi.waitFor(() => expect(editor().text()).toContain(b.name));
    await editor().findAll("button").find((button) => button.text() === "保存草稿")!.trigger("click");
    await vi.waitFor(() => expect(writes).toEqual([{
      path: "/api/v1/attr/versions/version-b", method: "PUT", body: expect.objectContaining({ version: 7 }),
    }]));
    await vi.waitFor(() => expect(app.get("button.new-button").attributes("disabled")).toBeUndefined());
    await app.get("button.new-button").trigger("click");
    expect(editor().text()).toContain("新建属性模板");
    expect(writes).toHaveLength(1);
  } finally {
    app.unmount();
    cache.clear();
    onlineManager.setOnline(true);
    vi.unstubAllGlobals();
  }
});
