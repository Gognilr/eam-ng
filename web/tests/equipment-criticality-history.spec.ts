import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import ElementPlus from "element-plus";
import { createPinia, setActivePinia } from "pinia";
import { afterEach, expect, it, vi } from "vitest";
import { registerAuthDirective } from "@/app/directives/auth";
import { registerMenuRoutes, router } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";
import EquipmentDetailView from "@/modules/asset/views/EquipmentDetailView.vue";

const id = (n: number) => "00000000-0000-4000-8000-" + String(n).padStart(12, "0");
const ledger = "/asset/equipments";
const menus = [{ code: "equipment", name: "设备台账", routePath: ledger, children: [] }];
const view = "asset:equipment:view";
const readHistory = "asset:criticality:edit";
const user = { id: id(9), username: "fixture", menus, permissions: [view, readHistory] };
const pump = { id: id(1), name: "备用泵", equipCode: "EQ0000001", criticality: "C", version: 3 };
const detail = ledger + "/" + pump.id;
const second = ledger + "/" + id(2);
const row = { id: id(3), equipmentId: pump.id, assessedAt: "2026-12-05T16:00:00Z", resultLevel: "B",
  sScore: 5, eScore: 1, pScore: 3, mScore: 7, fScore: 0, weightedScore: 3.5, basis: "设备子类本节点强制定为 B 级",
  assessorId: id(11), version: 87, modelSnapshot: { directS: 5, note: "不可见模型" }, remark: "无关备注" };
const page = (items: unknown[], index = 1, total = items.length) => ({ items, total, page: index, size: 20 });
const json = (value: unknown, status = 200) =>
  new Response(JSON.stringify(value), { status, headers: { "Content-Type": "application/json" } });
const requests: Request[] = [];
const reads = () => requests.filter(req => new URL(req.url).pathname.endsWith("/criticality"));
const hidden = /00000000-|不可见|模型版本|87|无关备注|受限|directS/;
let app: VueWrapper;
let cache: QueryClient;
const panel = () => app.get('[aria-label="关键性评估历史"]');
const button = (label: string) => panel().findAll("button").find(b => b.text() === label);
const expand = "查看评估历史";
async function click(label: string) {
  const target = button(label);
  expect(target, label).toBeDefined();
  await target!.trigger("click");
  await flushPromises();
}
async function open(
  reply: (url: URL) => Response | Promise<Response> = () => json(page([row])),
  permissions = user.permissions, installation = "",
) {
  const pinia = createPinia();
  setActivePinia(pinia);
  useAuthStore().setUser({ ...user, permissions });
  registerMenuRoutes(menus);
  await router.push(ledger + "?history=true&page=2");
  await router.push(detail + installation);
  cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  requests.length = 0;
  vi.stubGlobal("fetch", async (request: Request) => {
    requests.push(request);
    const url = new URL(request.url);
    const path = url.pathname.replace(/^\/api\/v1/, "");
    if (path === detail) return json(pump);
    if (path === second) return json({ ...pump, id: id(2), name: "新泵", criticality: null });
    if (path.endsWith("/criticality")) return reply(url);
    if (path.endsWith("/installations") && url.searchParams.get("installationId") === id(4)) {
      return json(page([{ id: id(4), equipmentId: pump.id, locationId: id(6), tagNo: "P-旧",
        installedAt: "2026-01-01T00:00:00Z", removedAt: "2026-02-01T00:00:00Z" }]));
    }
    if (path.endsWith("/timeline") || path.endsWith("/installations")) return json(page([]));
    return json({ detail: "受限" }, 403);
  });
  app = mount(EquipmentDetailView, {
    global: { plugins: [pinia, router, registerAuthDirective, ElementPlus, [VueQueryPlugin, { queryClient: cache }]] },
  });
  await flushPromises();
}

afterEach(() => {
  app?.unmount();
  cache?.clear();
  registerMenuRoutes([]);
  vi.unstubAllGlobals();
});

it("AC-ASSET-006 W03 展开才读，原五分与当时结论独立于档案和当前模型，只保留展示字段", async () => {
  await open();
  expect(app.text()).toContain(pump.equipCode);
  expect(reads()).toHaveLength(0);
  await click(expand);
  expect(app.get('[aria-label="设备铭牌"]').text()).toContain("当前关键性C");
  for (const text of ["2026-12-06", "当次等级B", "安全影响（S）5", "环保影响（E）1", "生产影响（P）3",
    "维修难度与成本（M）7", "故障频率（F）0", "加权得分3.50", row.basis]) expect(panel().text()).toContain(text);
  expect(panel().html()).not.toMatch(hidden);
  expect(JSON.stringify(cache.getQueriesData({ queryKey: ["asset", "equipment", pump.id, "criticality"] })))
    .not.toMatch(/不可见模型|无关备注|assessorId/);
  expect(requests.every(req => req.method === "GET")).toBe(true);
  expect(requests.map(req => new URL(req.url).pathname.slice(7)).sort()).toEqual([detail, detail + "/criticality", detail + "/timeline"]);
  expect(reads()[0]?.cache).toBe("no-store");
  await click("收起评估历史");
  expect(panel().text()).not.toContain(row.basis);
  await click(expand);
  expect(reads()).toHaveLength(2);
});

it.each([[view], [readHistory]])("仅有 %s 不能从 W03 查询历史", async permission => {
  await open(undefined, [permission]);
  expect(app.text()).not.toContain(expand);
  expect(reads()).toHaveLength(0);
});

it("未核对所选安装记录时不能展开", async () => {
  await open(undefined, [...user.permissions, "asset:location:view"], "?installationId=" + id(5));
  expect(app.text()).toContain("未找到匹配的安装记录");
  expect(app.text()).not.toContain(expand);
  expect(reads()).toHaveLength(0);
});

it("历史安装按原实物分页，保留导航，空尾页可回首页", async () => {
  const first = Array.from({ length: 20 }, (_, i) => ({ ...row, id: id(i + 40), basis: "依据" + i }));
  await open(url => json(url.searchParams.get("page") === "1" ? page(first, 1, 21) : page([], 2, 20)),
    [...user.permissions, "asset:location:view"], "?installationId=" + id(4));
  const path = router.currentRoute.value.fullPath;
  await click(expand);
  expect(panel().text()).toContain("所选安装");
  expect(panel().text().indexOf("依据0")).toBeLessThan(panel().text().indexOf("依据19"));
  await click("下一页");
  expect(panel().text()).toContain("本页暂无");
  expect(panel().text()).not.toContain("依据0");
  await click("返回第一页");
  expect(reads().map(req => new URL(req.url).search)).toEqual(["?page=1&size=20", "?page=2&size=20", "?page=1&size=20"]);
  expect(router.currentRoute.value.fullPath).toBe(path);
  expect(app.find("[data-selected-installation]").exists()).toBe(true);
});

it.each([
  page([row, { ...row, id: id(6), equipmentId: id(2) }]), page([row, row]), page([row], 2),
  page([row], 1, 0), { ...page([row]), size: 1 }, page([{ ...row, id: undefined }]),
])("错设备、重复、错页或不完整回执整页拒显 %#", async data => {
  await open(() => json(data));
  await click(expand);
  expect(panel().text()).toContain("无法核对");
  expect(panel().text()).not.toContain(row.basis);
});

it("缺项不推导，异常文本不直出，保留有效零分", async () => {
  await open(() => json(page([{ ...row, resultLevel: null, assessedAt: undefined, sScore: null,
    weightedScore: null, basis: "受限" + row.assessorId }, { ...row, id: id(50), basis: row.modelSnapshot }])));
  await click(expand);
  expect(panel().text()).toContain("故障频率（F）0");
  expect(panel().text()).toContain("当次等级—");
  expect(panel().text()).toContain("加权得分—");
  expect(panel().text()).not.toMatch(hidden);
});

it.each([403, 404, 503])("失效后遇 %s 不沿用成功缓存或服务端明细", async status => {
  let failed = false;
  await open(() => failed ? json({ detail: "受限" + row.assessorId }, status) : json(page([row])));
  await click(expand);
  expect(panel().text()).toContain(row.basis);
  failed = true;
  await cache.invalidateQueries({ queryKey: ["asset", "equipment", pump.id, "criticality"] });
  expect(panel().text()).toContain(status === 403 ? "无查看权限" : status === 404 ? "无可见记录" : "读取失败");
  expect(panel().text()).not.toContain(row.basis);
  expect(panel().text()).not.toMatch(hidden);
  expect(reads()).toHaveLength(2);
  if (status === 503) {
    failed = false;
    await click("重试");
    expect(panel().text()).toContain(row.basis);
    expect(requests.filter(r => r.url.endsWith(detail))).toHaveLength(1);
  }
});

it("设备、账号及授权变化后关闭入口，迟到成功与错误不回填", async () => {
  const pending: ((value: Response) => void)[] = [];
  await open(() => new Promise(resolve => pending.push(resolve)));
  await click(expand);
  expect(panel().text()).toContain("正在读取");
  await router.push(second);
  await flushPromises();
  expect(app.text()).toContain("新泵");
  await click(expand);
  useAuthStore().setUser({ ...user, id: id(21) });
  await flushPromises();
  await click(expand);
  expect(pending).toHaveLength(3);
  pending[2]!(json(page([])));
  pending[1]!(json({ detail: "受限" }, 403));
  pending[0]!(json(page([row])));
  await flushPromises();
  expect(panel().text()).toContain("暂无关键性评估记录");
  expect(panel().text()).not.toMatch(/强制|权限|受限/);
  await click("收起评估历史");
  await click(expand);
  useAuthStore().setUser({ ...user, id: id(21), permissions: [view] });
  pending[3]!(json(page([{ ...row, equipmentId: id(2) }])));
  await flushPromises();
  expect(app.text()).not.toContain(expand);
  expect(app.text()).not.toContain(row.basis);
  expect(reads()).toHaveLength(4);
});

it("T12 整体失效时先重读父档案，不抢发即将卸载的旧请求，重新展开读新结果", async () => {
  let next = false;
  await open(() => json(page([{ ...row, basis: next ? "新结论" : "旧结论" }])));
  await click(expand);
  expect(panel().text()).toContain("旧结论");
  next = true;
  await cache.invalidateQueries({ queryKey: ["asset"] });
  await flushPromises();
  expect(panel().text()).not.toContain("旧结论");
  expect(reads()).toHaveLength(1);
  await click(expand);
  expect(panel().text()).toContain("新结论");
  expect(reads()).toHaveLength(2);
});

it("收起取消在途读取，同实物再展开不会沿用迟到页", async () => {
  const pending: ((value: Response) => void)[] = [];
  await open(() => new Promise(resolve => pending.push(resolve)));
  await click(expand);
  await click("收起评估历史");
  expect(reads()[0]?.signal.aborted).toBe(true);
  await click(expand);
  expect(pending).toHaveLength(2);
  pending[1]!(json(page([])));
  pending[0]!(json(page([row])));
  await flushPromises();
  expect(panel().text()).toContain("暂无关键性评估记录");
  expect(panel().text()).not.toContain(row.basis);
});
