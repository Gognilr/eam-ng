import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import { createPinia, setActivePinia } from "pinia";
import ElementPlus from "element-plus";
import { afterEach, expect, it, vi } from "vitest";
import { registerAuthDirective } from "@/app/directives/auth";
import { registerMenuRoutes, router } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";
import EquipmentDetailView from "@/modules/asset/views/EquipmentDetailView.vue";

const uuid = (n: number) => "00000000-0000-4000-8000-" + String(n).padStart(12, "0");
const ledger = "/asset/equipments";
const menus = [{ code: "equipment", name: "设备台账", routePath: ledger, children: [] }];
const view = "asset:equipment:view";
const user = { id: uuid(9), username: "fixture", menus, permissions: [view] };
const pump = { id: uuid(1), version: 3, name: "备用泵", equipCode: "EQ0000001", attrVersionId: uuid(8),
  attrs: { person: "受限人员", private: uuid(77), key: "未知旧键", value: "新版默认值" } };
const detail = ledger + "/" + pump.id;
const second = ledger + "/" + uuid(2);
const reading = "9007199254740993.1234567890123400";
const original = { equipmentId: pump.id, version: pump.version, attrVersionId: pump.attrVersionId, parameters: [
  { groupName: "泵体", name: "原功率", values: [reading], unit: "kW" },
  { groupName: "泵体", name: "备用", values: ["false"] },
  { groupName: "轴承", name: "振动（驱动端）", values: ["0.00"], unit: "mm/s" },
  { groupName: "轴承", name: "振动（非驱动端）", values: ["1.2300"], unit: "mm/s" },
  { name: "级数", values: ["0"] },
  { name: "介质", values: ["B", "A", "B"] },
  { groupName: "泵体", name: "核对人", values: [] },
  { groupName: "泵体", name: "资料", values: ["说明书"], fileId: uuid(90) },
] };
const json = (data: unknown, status = 200) =>
  new Response(JSON.stringify(data), { status, headers: { "Content-Type": "application/json" } });
const requests: Request[] = [];
const reads = () => requests.filter(req => req.url.endsWith("/parameters"));
let app: VueWrapper;
let cache: QueryClient;
const panel = () => app.get('[aria-label="技术参数"]');
const forbidden = /受限|未知旧键|新版|00000000-|attrVersionId|attrs|隐藏|已脱敏/;

async function open(
  parameters: () => Response | Promise<Response> = () => json(original),
  archive: () => Response = () => json(pump),
  history?: string,
) {
  const pinia = createPinia();
  setActivePinia(pinia);
  useAuthStore().setUser({ ...user, permissions: history ? [view, "asset:location:view"] : [view] });
  registerMenuRoutes(menus);
  await router.push(ledger);
  await router.push(detail + (history ? "?installationId=" + history : ""));
  cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  requests.length = 0;
  vi.stubGlobal("fetch", async (request: Request) => {
    requests.push(request);
    const path = new URL(request.url).pathname.replace(/^\/api\/v1/, "");
    if (path === detail) return archive();
    if (path === second) return json({ ...pump, id: uuid(2), name: "新泵" });
    if (path === detail + "/parameters" || path === second + "/parameters") return parameters();
    if (path.endsWith("/timeline") || path.endsWith("/installations")) return json({ items: [], total: 0, page: 1, size: 20 });
    return json({ detail: "受限对象" }, 403);
  });
  app = mount(EquipmentDetailView, {
    global: { plugins: [pinia, router, registerAuthDirective, ElementPlus, [VueQueryPlugin, { queryClient: cache }]] },
  });
  await vi.waitFor(() => expect(app.text()).toContain(history ? "未找到匹配的安装记录" : pump.equipCode));
  await flushPromises();
}

afterEach(() => {
  app?.unmount();
  cache?.clear();
  registerMenuRoutes([]);
  vi.unstubAllGlobals();
});

it("AC-ATTR-001 / W03 原版顺序、精度、成对侧、多值和空值，设备读者不查询模板或引用", async () => {
  await open();
  expect(panel().findAll("h3").map(h => h.text())).toEqual(["泵体", "轴承", "泵体"]);
  expect(panel().findAll("dt").map(dt => dt.text())).toEqual(original.parameters.map(row => row.name));
  expect(panel().findAll("dd").map(dd => dd.text().replace(/\s/g, ""))).toEqual([
    reading + "kW", "false", "0.00mm/s", "1.2300mm/s", "0", "BAB", "—", "说明书",
  ]);
  expect(panel().html()).not.toMatch(forbidden);
  expect(requests.every(r => r.method === "GET")).toBe(true);
  expect(requests.map(r => new URL(r.url).pathname.slice(7)).sort()).toEqual([detail, detail + "/parameters", detail + "/timeline"]);
  expect(reads()).toHaveLength(1);
  expect(reads()[0]?.cache).toBe("no-store");
});

it.each([null, undefined])("主档缺原参数版本 %s 时不查新版或解释原值", async attrVersionId => {
  await open(undefined, () => json({ ...pump, attrVersionId }));
  expect(panel().text()).toContain("缺少原版参数资料");
  expect(reads()).toHaveLength(0);
  expect(app.text()).not.toMatch(forbidden);
});

it.each([
  { attrVersionId: null, message: "缺少原版参数资料" },
  { attrVersionId: pump.attrVersionId, message: "暂无可显示的技术参数" },
])("原定义缺失和空清单分别提示 $message", async ({ attrVersionId, message }) => {
  await open(() => json({ ...original, attrVersionId, parameters: [] }));
  expect(panel().text()).toContain(message);
  expect(panel().text()).not.toMatch(forbidden);
  expect(reads()).toHaveLength(1);
});

it.each([
  { equipmentId: uuid(2) }, { version: 4 }, { attrVersionId: uuid(5) }, { attrVersionId: null },
  { parameters: [{ name: "受限", values: [uuid(80)] }] },
  { parameters: [{ name: "受限", values: [false] }] },
  { parameters: [{ name: "受限", values: [{ name: "受限人员" }] }] },
])("拒绝错配或异常整份回执 %#，从主档重新核对", async override => {
  let mismatch = true;
  await open(() => json(mismatch ? { ...original, ...override } : original));
  expect(panel().text()).toContain("无法核对");
  expect(panel().text()).not.toMatch(/原功率|受限|00000000-/);
  mismatch = false;
  await panel().get("button").trigger("click");
  await vi.waitFor(() => expect(panel().text()).toContain(reading));
  expect(requests.filter(r => r.url.endsWith(detail))).toHaveLength(2);
});

it.each([403, 404])("已见参数后重新核对遇到 %s 清空旧内容，不回显原因或标识", async status => {
  let denied = false;
  await open(() => denied ? json({ detail: "受限人员" }, status) : json(original));
  expect(panel().text()).toContain("说明书");
  denied = true;
  await cache.invalidateQueries();
  await vi.waitFor(() => expect(panel().text()).toContain(status === 403 ? "无查看权限" : "无可见记录"));
  expect(panel().text()).not.toMatch(/说明书|原功率|受限|00000000-/);
});

it("仅重试参数读取故障，不重新读取主档", async () => {
  let failed = true;
  await open(() => failed ? json({ detail: "受限资料" }, 503) : json(original));
  expect(panel().text()).toContain("读取失败");
  expect(panel().text()).not.toMatch(forbidden);
  failed = false;
  await panel().get("button").trigger("click");
  await vi.waitFor(() => expect(panel().text()).toContain(reading));
  expect(requests.filter(r => r.url.endsWith(detail))).toHaveLength(1);
  expect(reads()).toHaveLength(2);
});

it("AC-ASSET-009 实物、版本、账号或权限切换后不串档，撤权期间的迟到结果无效", async () => {
  const pending: ((value: Response) => void)[] = [];
  await open(() => new Promise(resolve => pending.push(resolve)));
  expect(panel().text()).toContain("正在读取");
  await router.push(second);
  await vi.waitFor(() => expect(pending).toHaveLength(2));
  const next = { ...original, equipmentId: uuid(2), version: 4, attrVersionId: uuid(6) };
  cache.setQueryData(["asset", "equipment", uuid(2), user.id, 0], { ...pump, id: uuid(2), version: 4, attrVersionId: uuid(6) });
  await vi.waitFor(() => expect(pending).toHaveLength(3));
  pending[2]!(json(next));
  await vi.waitFor(() => expect(panel().text()).toContain(reading));
  pending[0]!(json(original));
  pending[1]!(json({ ...original, equipmentId: uuid(2), parameters: [] }));
  await flushPromises();
  expect(panel().text()).toContain(reading);
  const other = { ...user, id: uuid(12) };
  useAuthStore().setUser(other);
  await vi.waitFor(() => expect(pending).toHaveLength(4));
  expect(app.text()).not.toContain("说明书");
  useAuthStore().setUser({ ...other, permissions: [view, "asset:class:view"] });
  await vi.waitFor(() => expect(pending).toHaveLength(5));
  pending[3]!(json({ ...original, equipmentId: uuid(2) }));
  await flushPromises();
  expect(app.text()).not.toContain("说明书");
  useAuthStore().setUser({ ...other, permissions: [] });
  pending[4]!(json({ ...original, equipmentId: uuid(2) }));
  await flushPromises();
  expect(app.text()).not.toMatch(/技术参数|说明书|新泵/);
  expect(reads()).toHaveLength(5);
});

it("历史安装不匹配时不查询或展示参数，返回当前档案重新读取", async () => {
  await open(undefined, undefined, uuid(20));
  expect(reads()).toHaveLength(0);
  expect(app.text()).not.toContain("技术参数");
  await app.get("[data-open-current-equipment]").trigger("click");
  await vi.waitFor(() => expect(panel().text()).toContain(reading));
  expect(reads()).toHaveLength(1);
});
