import { mount } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia } from "pinia";
import ElementPlus from "element-plus";
import { expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import { useAuthStore } from "@/app/stores/auth";
import EquipmentHistory from "@/modules/asset/components/EquipmentHistory.vue";
import EquipmentEventVoid from "@/modules/asset/components/EquipmentEventVoid.vue";

it.each([
  [409, "履历版本或可用操作已变化"],
  [404, "当前不能作废该履历"],
  [500, "未能核实作废结果"],
] as const)("AC-ASSET-009：作废返回 %i 时要求回读，不重投", async (status, expected) => {
  const equipmentId = "00000000-0000-4000-8000-000000000501";
  const id = "00000000-0000-4000-8000-000000000503";
  const pinia = createPinia();
  useAuthStore(pinia).setUser({ id: "operator", permissions: ["asset:equipment:record"] });
  const calls: string[] = [];
  const onReadback = vi.fn();
  vi.stubGlobal("fetch", vi.fn(async (req: Request) => {
    calls.push(req.method + " " + new URL(req.url).pathname);
    return Response.json({ detail: "合成拒绝" }, { status });
  }));
  const view = mount(EquipmentEventVoid, {
    props: { equipmentId, event: { id, equipmentId, version: 1, availableActions: [{ code: "void" }] }, onReadback },
    global: { plugins: [pinia, ElementPlus] },
  });
  try {
    await view.get("button").trigger("click");
    await vi.waitFor(() => expect(view.find("textarea").exists()).toBe(true));
    await view.get("textarea").setValue("合成更正");
    await view.findAll("button").find((b) => b.text() === "确认作废")!.trigger("click");
    await vi.waitFor(() => expect(onReadback).toHaveBeenCalledTimes(1));
    expect(onReadback).toHaveBeenCalledWith(expect.stringContaining(expected));
    expect(calls).toEqual(["POST /api/v1/asset/equipments/" + equipmentId + "/events/" + id + "/actions/void"]);
    expect(view.get<HTMLButtonElement>("button").element.disabled).toBe(true);
  } finally {
    view.unmount();
    vi.unstubAllGlobals();
  }
});

it("AC-ASSET-009：履历按服务端类型重查第一页，旧页响应不回填，保留已作废记录及服务端动作", async () => {
  const id = "00000000-0000-4000-8000-000000000501";
  const endpoint = "/api/v1/asset/equipments/" + id + "/timeline";
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/", component: EquipmentHistory }] });
  await router.push("/");
  const pinia = createPinia();
  useAuthStore(pinia).setUser({
    id: "00000000-0000-4000-8000-000000000502",
    permissions: ["asset:equipment:view", "asset:equipment:record"],
    menus: [{ code: "ledger", routePath: "/asset/equipments", children: [] }],
  });
  const cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const calls: Array<{ type: string | null; page: number }> = [];
  const pending: Array<{ signal: AbortSignal; deliver: (response: Response) => void }> = [];
  function report(eventType: string, page = 1, total = 1, old = false) {
    const item = { id: "00000000-0000-4000-8000-000000000503", equipmentId: id, eventType, version: 1,
      title: old ? "旧类别迟到记录" : "合成" + eventType, occurredAt: "2026-12-01T01:00:00Z",
      availableActions: eventType === "REPAIR" ? [{ code: "void", name: "作废履历" }] : [] };
    const voided = { ...item, id: "00000000-0000-4000-8000-000000000504", title: "保留原演练事件",
      voided: true, voidReason: "合成作废原因", availableActions: [] };
    return Response.json({ page, total, size: 20, items: eventType === "REPAIR" ? [item, voided] : [item] });
  }
  vi.stubGlobal("fetch", vi.fn(async (req: Request) => {
    const url = new URL(req.url);
    expect(req.method + " " + url.pathname).toBe("GET " + endpoint);
    expect(url.searchParams.get("size")).toBe("20");
    const type = url.searchParams.get("eventType"), page = Number(url.searchParams.get("page"));
    calls.push({ type, page });
    if (!type && page === 2) return new Promise<Response>((deliver) => pending.push({ signal: req.signal, deliver }));
    if (type === "SEAL") return report("REPAIR"); // 不接受与本次类型不符的响应。
    if (type === "REPAIR") return report("REPAIR", 1, 2);
    return report("INSTALL", page, 22);
  }));
  const editor = mount(EquipmentHistory, {
    props: { equipmentId: id, allowLocation: false },
    global: { plugins: [pinia, router, ElementPlus, [VueQueryPlugin, { queryClient: cache }]] },
  });
  try {
    const history = editor.get("[data-equipment-events]");
    await vi.waitFor(() => expect(history.text()).toContain("合成INSTALL"));
    const filter = history.get('select[aria-label="事件类型"]');
    await history.get('[aria-label="下一页"]').trigger("click");
    await vi.waitFor(() => expect(pending).toHaveLength(1));
    await filter.setValue("REPAIR");
    await vi.waitFor(() => expect(history.text()).toContain("合成REPAIR"));
    expect(history.text()).toContain("合成作废原因");
    expect(history.findAll("button").filter((button) => button.text() === "作废履历")).toHaveLength(1);
    expect(pending[0]!.signal.aborted).toBe(true);
    pending[0]!.deliver(report("INSTALL", 2, 22, true));
    expect(history.text()).not.toContain("旧类别迟到记录");
    expect(calls).toEqual([{ type: null, page: 1 }, { type: null, page: 2 }, { type: "REPAIR", page: 1 }]);

    await filter.setValue("SEAL");
    await vi.waitFor(() => expect(history.text()).toContain("设备履历与当前实物或事件类型不匹配"));
    expect(history.text()).not.toContain("合成REPAIR");
    await filter.setValue("");
    await vi.waitFor(() => expect(history.text()).toContain("合成INSTALL"));
    expect(calls.at(-1)).toEqual({ type: null, page: 1 });
  } finally {
    pending.forEach(({ deliver }) => deliver(report("INSTALL", 2, 22, true)));
    editor.unmount();
    cache.clear();
    vi.unstubAllGlobals();
  }
});
