import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { mount } from "@vue/test-utils";
import { createPinia, setActivePinia } from "pinia";
import ElementPlus from "element-plus";
import { describe, expect, it, vi } from "vitest";
import type { components } from "@/api/generated/schema";
import { registerAuthDirective } from "@/app/directives/auth";
import { registerMenuRoutes, router } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";
import EquipmentDetailView from "@/modules/asset/views/EquipmentDetailView.vue";

type Archive = components["schemas"]["EquipmentArchiveRef"];
const uuid = (n: number) => "00000000-0000-4000-a000-" + String(n).padStart(12, "0");
const parent = uuid(1), oldInstallation = uuid(2), oldLocation = uuid(3), location = uuid(4);
const ledger = "/asset/equipments", detail = ledger + "/" + parent;
function json(data: unknown) {
  return new Response(JSON.stringify(data), { headers: { "Content-Type": "application/json" } });
}

describe("WP-2.8 普通现时档案接入名称与备注维护", () => {
  it("保存并读回后更新同一铭牌；历史/报废时不显示维护入口，历史定位仍保留原实物", async () => {
    const pinia = createPinia();
    setActivePinia(pinia);
    const menus = [{ code: "equipment", name: "设备台账", routePath: ledger, children: [] }];
    useAuthStore(pinia).setUser({ id: uuid(8), username: "test", menus,
      permissions: ["maint:wo:view", "maint:wo:create", "asset:equipment:view", "asset:equipment:edit", "asset:location:view","asset:change:view","asset:change:apply"] });
    registerMenuRoutes(menus);
    await router.push(ledger);
    await router.push(detail);
    const cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
    let row: Archive = { id: parent, name: "现名", tagNo: "P-202", locationId: location, equipCode: "EQ0000001",
      version: 3, useStatus: "RUNNING", availableActions: [{ code: "edit", label: "维护设备" }] };
    let written = 0;
    vi.stubGlobal("fetch", vi.fn(async (request: Request) => {
      const { pathname } = new URL(request.url);
      const path = pathname.replace(/^\/api\/v1/, "");
      if (request.method === "PUT" && path === detail) {
        expect(await request.json()).toEqual({ version: 3, name: "核对后的名称" });
        written++;
        row = { ...row, name: "核对后的名称", version: 4 };
        return json({ equipmentId: parent, version: 4 });
      }
      if (request.method !== "GET") throw new Error("未批准的写入：" + path);
      if (path === detail) return json(row);
      if (path === detail + "/timeline") return json({ page: 1, total: 0, size: 20, items: [] });
      if (path === detail + "/installations") return json({ page: 1, total: 1, size: 20, items: [{
        id: oldInstallation, equipmentId: parent, locationId: oldLocation, tagNo: "P-101",
        installedAt: "2026-03-01T00:00:00Z", removedAt: "2026-04-01T00:00:00Z",
      }] });
      throw new Error("未登记查询：" + path);
    }));
    const wrapper = mount(EquipmentDetailView, {
      global: { plugins: [pinia, router, ElementPlus, registerAuthDirective, [VueQueryPlugin, { queryClient: cache }]] },
    });
    const button = "[data-equipment-basics-open]";
    try {
      await vi.waitFor(() => expect(wrapper.find(button).exists()).toBe(true));
      expect(wrapper.find("[data-master-edit]").exists()).toBe(true);
      expect(wrapper.find("[data-replacement]").exists()).toBe(true);
      expect(wrapper.find("[data-work-orders]").exists()).toBe(true);
      await wrapper.get(button).trigger("click");
      const field = '[aria-label="设备名称"]';
      await vi.waitFor(() => expect(wrapper.find(field).exists()).toBe(true));
      await wrapper.get(field).setValue("核对后的名称");
      await wrapper.get("[data-equipment-basics-review]").trigger("click");
      await wrapper.get("[data-equipment-basics-confirm]").trigger("click");
      await vi.waitFor(() => expect(wrapper.get(".nameplate h2").text()).toContain("核对后的名称"));
      expect(wrapper.get(".nameplate").text()).toContain("已保存并核对档案版本 4");
      await router.push(detail + "?installationId=" + oldInstallation);
      await vi.waitFor(() => expect(wrapper.find("[data-selected-installation]").exists()).toBe(true));
      expect(wrapper.find(button).exists()).toBe(false);
      expect(wrapper.find("[data-master-edit]").exists()).toBe(false);
      expect(wrapper.find("[data-replacement]").exists()).toBe(false);
      expect(wrapper.get("[data-selected-installation]").text()).toContain("P-101");
      row = { ...row, version: 5, useStatus: "SCRAPPED" };
      await router.push(detail);
      await cache.invalidateQueries({ queryKey: ["asset", "equipment", parent] });
      await vi.waitFor(() => expect(wrapper.get(".nameplate").text()).toContain("已报废"));
      expect(wrapper.find(button).exists()).toBe(false);
      expect(wrapper.find("[data-master-edit]").exists()).toBe(false);
      expect(wrapper.find("[data-replacement]").exists()).toBe(false);
      expect(written).toBe(1);
    } finally {
      wrapper.unmount();
      cache.clear();
      registerMenuRoutes([]);
      vi.unstubAllGlobals();
    }
  });
});

describe("AC-ASSET-003 关联换装", () => {
  it("按两项申请的版本执行并核对同一回执，不能再次执行", async () => {
    const pinia = createPinia();
    setActivePinia(pinia);
    useAuthStore(pinia).setUser({ id: uuid(8), username: "test", menus: [], permissions: ["asset:change:execute"] });
    const cache = new QueryClient();
    const pair = { removeId: uuid(11), installId: uuid(12), removeVersion: 2, installVersion: 4, originalCode: "EQ-017", replacementCode: "EQ-042" };
    let reads = 0, writes = 0;
    const executedAt = "2020-01-02T00:00:00+08:00";
    vi.stubGlobal("fetch", vi.fn(async (request: Request) => {
      const path = new URL(request.url).pathname;
      const base = "/api/v1/asset/replacements/" + pair.removeId;
      if (request.method === "GET" && path === base) {
        reads++;
        return json({ ...pair, completed: writes === 1, executedAt: writes ? executedAt : undefined, availableActions: writes ? [] : ["execute"] });
      }
      expect(path).toBe(base + "/actions/execute");
      expect(await request.json()).toEqual({ removeVersion: 2, installVersion: 4, executedAt });
      writes++;
      return json(pair);
    }));
    const component = (await import("@/modules/asset/components/EquipmentReplacement.vue")).default;
    const wrapper = mount(component, { props: { changeId: pair.removeId },
      global: { plugins: [pinia, router, [VueQueryPlugin, { queryClient: cache }]] } });
    try {
      await vi.waitFor(() => expect(wrapper.text()).toContain("EQ-017"));
      expect(wrapper.text()).toContain("EQ-042");
      await wrapper.get('input[type="datetime-local"]').setValue("2020-01-02T00:00");
      expect(wrapper.get("button").attributes("disabled")).toBeDefined();
      await wrapper.get('input[type="checkbox"]').setValue(true);
      await wrapper.get("button").trigger("click");
      await vi.waitFor(() => expect(wrapper.text()).toContain("换装已执行"));
      expect(wrapper.find("button").exists()).toBe(false);
      expect([reads, writes]).toEqual([2, 1]);
    } finally { wrapper.unmount(); cache.clear(); vi.unstubAllGlobals(); }
  });
});
