import { mount } from "@vue/test-utils";
import { createPinia } from "pinia";
import ElementPlus from "element-plus";
import { expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import { useAuthStore } from "@/app/stores/auth";
import { importsRoutes } from "@/modules/imports/routes";
import ImportReceiptView from "@/modules/imports/views/ImportReceiptView.vue";

it("AC-IMP-002：回执不可见时仍能返回导入任务，不回显范围外详情", async () => {
  const id = "00000000-0000-4000-8000-000000000501";
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/", children: importsRoutes }] });
  await router.push({ name: "import-receipt", params: { id } });
  const pinia = createPinia();
  useAuthStore(pinia).setUser({ id: "operator", permissions: [] });
  const calls: string[] = [];
  vi.stubGlobal("fetch", vi.fn(async (req: Request) => {
    calls.push(req.method + " " + new URL(req.url).pathname);
    return Response.json({ detail: "范围外样本" }, { status: 404 });
  }));
  const view = mount(ImportReceiptView, { global: { plugins: [router, pinia, ElementPlus] } });
  try {
    await vi.waitFor(() => expect(view.text()).toContain("回执已不可访问"));
    expect(view.text()).not.toContain("范围外样本");
    expect(view.get("a").attributes("href")).toBe("/imports");
    expect(calls).toEqual(["GET /api/v1/imports/jobs/" + id]);
    expect(view.get("a").text()).toBe("返回导入任务");
  } finally {
    view.unmount();
    vi.unstubAllGlobals();
  }
});
