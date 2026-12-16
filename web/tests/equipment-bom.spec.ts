import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia, setActivePinia } from "pinia";
import ElementPlus from "element-plus";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { registerAuthDirective } from "@/app/directives/auth";
import { registerMenuRoutes, router } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";
import EquipmentDetailView from "@/modules/asset/views/EquipmentDetailView.vue";

const uuid = (n: number) => "00000000-0000-4000-a000-" + String(n).padStart(12, "0");
const equipment = uuid(1), model = uuid(2), equipmentClass = uuid(3), past = uuid(4), location = uuid(5);
const ledger = "/asset/equipments";
const detail = ledger + "/" + equipment;
const modelDetail = "/asset/models/" + model;
const equipmentBom = detail + "/bom";
const modelBom = modelDetail + "/bom";
const bom = '[data-page-code="asset.bom.detail"]';
const openBom = "[data-bom-toggle]";
const modelTab = '[data-bom-scope="model"]';
const equipmentTab = '[data-bom-scope="equipment"]';
const permits = ["asset:equipment:view", "asset:bom:edit"];
const menu = [{ code: "equipment", name: "设备台账", routePath: ledger, children: [] }];
const equipmentLine = {
  id: uuid(11), equipmentId: equipment, partName: "实物轴承", partCode: "BEARING",
  qty: 0, unit: "套", minStockQty: 0, keySpare: true, u8InvCode: "INV-DEMO",
};
const modelLine = { id: uuid(12), modelId: model, partName: "型号油封", qty: 1.125, unit: "个" };
type Receipt = (id: string, page: number, size: number) => Response | Promise<Response>;
let equipmentPage: Receipt;
let modelPage: Receipt;
let modelName: () => Response;
const second = uuid(8), secondModel = uuid(9);
let bound: string | null;
let view: VueWrapper | undefined;
let cache: QueryClient;
let calls: string[];
function json(value: unknown, status = 200) {
  return new Response(JSON.stringify(value), { status, headers: { "Content-Type": "application/json" } });
}
function receipt(items: unknown[], page: number, size: number, total = items.length) {
  return json({ items, page, size, total });
}
function bomRequests() {
  return calls.filter((path) => path.endsWith("/bom") || path.startsWith("/asset/models/"));
}

beforeEach(() => {
  calls = [];
  bound = model;
  equipmentPage = (_, page, size) => receipt([equipmentLine], page, size);
  modelPage = (_, page, size) => receipt([modelLine], page, size);
  modelName = () => json({ id: model, classId: equipmentClass, modelNo: "CP-28", remark: "无关型号备注" });
});

async function viewArchive(permission = permits, path = detail) {
  const pinia = createPinia();
  setActivePinia(pinia);
  useAuthStore(pinia).setUser({ username: "test", permissions: permission, menus: menu });
  registerMenuRoutes(menu);
  await router.push(ledger);
  await router.push(path);
  cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  vi.stubGlobal("fetch", vi.fn(async (request: Request) => {
    const { pathname, searchParams } = new URL(request.url);
    const endpoint = pathname.replace(/^\/api\/v1/, "");
    const page = Number(searchParams.get("page"));
    const size = Number(searchParams.get("size"));
    calls.push(endpoint);
    if (request.method !== "GET") throw new Error("BOM 核对只读");
    if (endpoint === detail) {
      return json({ id: equipment, equipCode: "EQ0000001", name: "循环泵", modelId: bound,
        classId: equipmentClass, version: 3 });
    }
    if (endpoint === ledger + "/" + second) {
      return json({ id: second, equipCode: "EQ0000002", name: "备用泵", modelId: secondModel,
        classId: equipmentClass, version: 1 });
    }
    if (endpoint === detail + "/timeline" || endpoint === ledger + "/" + second + "/timeline") return receipt([], page, size);
    if (endpoint === ledger + "/" + second + "/bom") return receipt([], page, size);
    if (endpoint === "/asset/models/" + secondModel + "/bom") return receipt([
      { id: uuid(13), modelId: secondModel, partName: "备用泵型号滤芯" },
    ], page, size);
    if (endpoint === detail + "/installations") {
      return receipt([{ id: past, equipmentId: equipment, locationId: location, tagNo: "P-101",
        installedAt: "2026-09-01T00:00:00Z", removedAt: "2026-10-01T00:00:00Z" }], page, size);
    }
    if (endpoint === equipmentBom) return equipmentPage(equipment, page, size);
    if (endpoint === modelBom) return modelPage(model, page, size);
    if (endpoint === modelDetail) return modelName();
    throw new Error("未登记查询：" + endpoint);
  }));
  view = mount(EquipmentDetailView, {
    global: { plugins: [pinia, router, registerAuthDirective, ElementPlus, [VueQueryPlugin, { queryClient: cache }]] },
  });
  const result = view;
  await vi.waitFor(() => expect(result.find(".nameplate").exists()).toBe(true));
  expect(bomRequests()).toEqual([]);
  return result;
}

afterEach(() => {
  view?.unmount();
  cache?.clear();
  registerMenuRoutes([]);
  vi.unstubAllGlobals();
});

describe("WP-2.8 W03：只看本实物或当前关联型号的有效 BOM", () => {
  it("原值含零；设备级和型号级独立分页，经核对的空列表不回退到另一来源", async () => {
    equipmentPage = (_, page, size) => receipt(page === 1 ? Array.from({ length: size }, (__, i) =>
      ({ ...equipmentLine, id: uuid(30 + i) })) : [{ ...equipmentLine, partName: "设备专用垫片", qty: null, unit: null, minStockQty: null }], page, size, size + 1);
    modelPage = (_, page, size) => receipt([], page, size);
    const app = await viewArchive();
    await app.get(openBom).trigger("click");
    await vi.waitFor(() => expect(app.get(bom).text()).toContain("实物轴承"));
    expect(app.get(bom).text()).toContain("0 套");
    expect(app.get(bom).text()).toContain("INV-DEMO");
    expect(app.get(bom).text()).toContain("不代表可用库存");
    await app.get(bom).get('[aria-label="下一页"]').trigger("click");
    await vi.waitFor(() => expect(app.get(bom).text()).toContain("设备专用垫片"));
    expect(app.get(bom).findAll("td").at(1)?.text()).toBe("未登记");
    expect(app.get(bom).findAll("td").at(3)?.text()).toBe("未登记");
    await app.get(modelTab).trigger("click");
    await vi.waitFor(() => expect(app.get(bom).text()).toContain("本型号暂无 BOM 明细"));
    expect(app.get(bom).text()).not.toContain("设备专用垫片");
    expect(bomRequests()).toEqual([equipmentBom, equipmentBom, modelBom]);
  });

  it("无 BOM 权限不显示入口，即使可查看实物档案也不查询 BOM", async () => {
    const app = await viewArchive(["asset:equipment:view"]);
    expect(app.find(bom).exists()).toBe(false);
    expect(bomRequests()).toEqual([]);
  });

  it("未绑定型号时不从 URL 或其他记录猜测型号", async () => {
    bound = null;
    const app = await viewArchive(permits, detail + "?modelId=" + model);
    await app.get(openBom).trigger("click");
    await app.get(modelTab).trigger("click");
    await vi.waitFor(() => expect(app.get(bom).text()).toContain("当前档案未关联型号"));
    expect(bomRequests().filter((path) => path.startsWith("/asset/models/"))).toEqual([]);
  });

  it("从原安装进入时，型号只取当前实物档案，区分历史与当前，并验证详情号牌", async () => {
    modelPage = (_, page, size) => receipt(page === 1 ? Array.from({ length: size }, (__, i) =>
      ({ ...modelLine, id: uuid(50 + i) })) : [{ ...modelLine, partName: "第二页的型号密封圈" }], page, size, size + 1);
    const app = await viewArchive([...permits, "asset:location:view", "asset:model:edit", "asset:class:view"],
      detail + "?installationId=" + past + "&modelId=" + uuid(99));
    expect(app.find("[data-selected-installation]").exists()).toBe(true);
    await app.get(openBom).trigger("click");
    await app.get(modelTab).trigger("click");
    await vi.waitFor(() => expect(app.get(bom).text()).toContain("CP-28"));
    expect(app.get(bom).text()).toContain("型号油封");
    expect(app.get(bom).text()).toContain("1.125 个");
    expect(app.get(bom).text()).toContain("不是该安装时点的快照");
    expect(app.get(bom).text()).not.toContain("无关型号备注");
    expect(bomRequests().filter((path) => path.startsWith("/asset/models/"))).toEqual([modelBom, modelDetail]);
    modelName = () => json({ id: uuid(99), modelNo: "错误型号" });
    await cache.invalidateQueries({ queryKey: ["asset", "bom-model-name"] });
    await vi.waitFor(() => expect(app.get(bom).text()).toContain("型号编号暂不可读取"));
    expect(app.get(bom).text()).toContain("型号油封");
    expect(app.get(bom).text()).not.toContain("错误型号");
    expect(app.get(bom).text()).not.toContain("CP-28");
    await app.get(bom).get('[aria-label="下一页"]').trigger("click");
    await vi.waitFor(() => expect(app.get(bom).text()).toContain("第二页的型号密封圈"));
  });

  it("切实物时当前型号会更新，旧型号的迟到回执不进入新档案", async () => {
    let finish!: () => void;
    modelPage = (_, page, size) => new Promise<Response>((resolve) => {
      finish = () => resolve(receipt([modelLine], page, size));
    });
    const app = await viewArchive();
    await app.get(openBom).trigger("click");
    await app.get(modelTab).trigger("click");
    await vi.waitFor(() => expect(finish).toBeTypeOf("function"));
    await router.push(ledger + "/" + second);
    await vi.waitFor(() => expect(app.get(".nameplate").text()).toContain("备用泵"));
    await app.get(openBom).trigger("click");
    await app.get(modelTab).trigger("click");
    await vi.waitFor(() => expect(app.get(bom).text()).toContain("备用泵型号滤芯"));
    finish();
    await flushPromises();
    expect(app.get(bom).text()).not.toContain("型号油封");
    expect(app.get(bom).text()).not.toContain("EQ0000001");
  });

  it("切换来源时旧回包不串入，服务端异父回执拦截；撤权刷新不显示已缓存清单", async () => {
    let finish!: () => void;
    equipmentPage = (_, page, size) => new Promise<Response>((resolve) => {
      finish = () => resolve(receipt([equipmentLine], page, size));
    });
    modelPage = (_, page, size) => receipt([{ ...modelLine, equipmentId: equipment }], page, size);
    const app = await viewArchive();
    await app.get(openBom).trigger("click");
    await vi.waitFor(() => expect(finish).toBeTypeOf("function"));
    await app.get(modelTab).trigger("click");
    await vi.waitFor(() => expect(app.get(bom).text()).toContain("无法核对清单与所选对象"));
    finish();
    await flushPromises();
    expect(app.get(bom).text()).not.toContain("实物轴承");
    expect(app.get(bom).text()).not.toContain("型号油封");
    modelPage = (_, page, size) => receipt([modelLine], page, size);
    await app.get(bom).get('[role="alert"] button').trigger("click");
    await vi.waitFor(() => expect(app.get(bom).text()).toContain("型号油封"));
    modelPage = () => json({ detail: "不应显示的范围详情" }, 403);
    await cache.invalidateQueries({ queryKey: ["asset", "bom"] });
    await vi.waitFor(() => expect(app.get(bom).text()).toContain("当前账号没有查看权限"));
    expect(app.get(bom).text()).not.toContain("型号油封");
    expect(app.get(bom).text()).not.toContain("不应显示的范围详情");
    expect(app.get(bom).text()).not.toContain("本型号暂无 BOM 明细");
    expect(app.get(equipmentTab).attributes("aria-pressed")).toBe("false");
  });
});
