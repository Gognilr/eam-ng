import { flushPromises, mount } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import ElementPlus, { ElSelect, ElTable } from "element-plus";
import { expect, it, vi } from "vitest";
import PrintTemplateView from "@/modules/print/views/PrintTemplateView.vue";

it("WP-1.14：打印预览随已保存版本和修订切换，迟到或其他会话修改的回执不展示", async () => {
  const a = { id: "ver-a", version: 0, versionNo: 1, status: "PUBLISHED", css: ".published{}", sampleModel: {} };
  let b = { id: "ver-b", version: 3, versionNo: 2, status: "DRAFT", css: ".draft{}", sampleModel: {}, availableActions: ["save"] };
  const print = () => ({ id: "template", code: "SIM", name: "合成模板", versions: [a, b] });
  const cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  let requestA: Request | undefined;
  let finishA: ((response: Response) => void) | undefined;
  let changeDuringPreview = false;
  vi.stubGlobal("fetch", vi.fn(async (req: Request) => {
    const { pathname: path } = new URL(req.url);
    if (path.endsWith("/admin/templates")) return Response.json([print()]);
    if (path.endsWith("/admin/templates/template")) return Response.json(print());
    if (path.endsWith("/ver-a/preview")) {
      requestA = req;
      return new Promise<Response>((resolve) => { finishA = resolve; });
    }
    if (path.endsWith("/ver-b/preview")) {
      if (changeDuringPreview) b = { ...b, version: b.version + 1, css: ".otherClientCss{}" };
      return Response.json({ html: "<p>草稿票面</p>" });
    }
    if (path.endsWith("/versions/ver-b") && req.method === "PUT") {
      b = { ...b, version: b.version + 1, css: ".saved{}" };
      return Response.json(b);
    }
    throw new Error("未登记的虚构请求：" + path);
  }));
  const app = mount(PrintTemplateView, { global: { plugins: [ElementPlus, [VueQueryPlugin, { queryClient: cache }]] } });
  const iframe = () => app.find('iframe[title="打印票面预览"]');
  const previewButton = () => app.findAll("button").find((el) => el.text() === "预览已保存版本")!;
  const startPreview = () => previewButton().trigger("click");
  try {
    await flushPromises();
    app.getComponent(ElTable).vm.$emit("row-click", print());
    await vi.waitFor(() => expect(app.text()).toContain("版本 1"));
    await startPreview();
    await vi.waitFor(() => expect(requestA).toBeDefined());
    app.getComponent(ElSelect).vm.$emit("update:modelValue", "ver-b");
    await vi.waitFor(() => expect(app.text()).toContain("版本 2"));
    finishA!(Response.json({ html: "<p>迟到的已发布票面</p>" }));
    await flushPromises();
    expect(iframe().exists()).toBe(false);
    expect(requestA?.signal.aborted).toBe(true);

    await startPreview();
    await vi.waitFor(() => expect(iframe().attributes("srcdoc")).toContain("草稿票面"));
    expect(iframe().attributes("srcdoc")).toContain(".draft{}");
    expect(iframe().attributes("srcdoc")).toContain("default-src 'none'");
    expect(iframe().attributes("sandbox")).toBe("");

    await app.get('[data-action="save"]').trigger("click");
    await vi.waitFor(() => expect(iframe().exists()).toBe(false));
    await vi.waitFor(() => expect(previewButton().attributes("disabled")).toBeUndefined());
    await startPreview();
    await vi.waitFor(() => expect(iframe().attributes("srcdoc")).toContain(".saved{}"));
    changeDuringPreview = true;
    await startPreview();
    await vi.waitFor(() => expect(app.text()).toContain("预览期间版本已更新"));
    expect(iframe().exists()).toBe(false);
  } finally {
    finishA?.(Response.json({ html: "" }));
    app.unmount();
    cache.clear();
    vi.unstubAllGlobals();
  }
});
