import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import { createPinia, setActivePinia } from "pinia";
import ElementPlus from "element-plus";
import { afterEach, expect, it, vi } from "vitest";
import { registerAuthDirective } from "@/app/directives/auth";
import { registerMenuRoutes, router } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";
import EquipmentDetailView from "@/modules/asset/views/EquipmentDetailView.vue";

const uuid = (n: number) => "00000000-0000-4000-a000-" + String(n).padStart(12, "0");
const ledger = "/asset/equipments";
const menus = [{ code: "equipment", name: "设备台账", routePath: ledger, children: [] }];
const view = "asset:equipment:view", classify = "asset:class:view", catalog = "asset:model:edit";
const user = { id: uuid(9), username: "fixture", menus, permissions: [view, classify, catalog] };
const pump = {
  id: uuid(1), version: 3, name: "备用泵", equipCode: "EQ0000001", tagNo: "旧位号",
  classId: uuid(2), modelId: uuid(3), manufacturerId: uuid(4), specialtyCode: "ME", domainCode: "A",
  designTagNo: "D-09", assetCategoryCode: "F-08", dynamicSealCount: 0, staticSealCount: null,
  attrs: { private: "受限参数" }, attrVersionId: uuid(8),
};
const detail = ledger + "/" + pump.id;
const category = "/asset/classes/" + pump.classId;
const model = "/asset/models/" + pump.modelId;
const maker = "/asset/manufacturers/" + pump.manufacturerId;
const classRow = { id: pump.classId, name: "离心泵", specialtyCode: "ME", domainCode: "A", enabled: true };
const modelRow = { id: pump.modelId, classId: pump.classId, manufacturerId: pump.manufacturerId,
  modelNo: "CP-09", enabled: false, commonAttrs: { value: "受限默认值" } };
const makerRow = { id: pump.manufacturerId, name: "试验泵厂", contact: "受限联系人", enabled: true };
const json = (data: unknown, status = 200) =>
  new Response(JSON.stringify(data), { status, headers: { "Content-Type": "application/json" } });
type Routes = Record<string, () => Response | Promise<Response>>;
let app: VueWrapper;
let cache: QueryClient;
let calls: string[];
const reads = () => calls.filter(path => !path.startsWith(ledger));
const plate = () => app.get(".nameplate").text();

async function open(overrides: Routes = {}, permissions = user.permissions) {
  const pinia = createPinia();
  setActivePinia(pinia);
  useAuthStore(pinia).setUser({ ...user, permissions: [...permissions] });
  registerMenuRoutes(menus);
  await router.push(ledger);
  await router.push(detail);
  cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const routes: Routes = {
    [detail]: () => json(pump), [category]: () => json(classRow),
    [model]: () => json(modelRow), [maker]: () => json(makerRow), ...overrides,
  };
  calls = [];
  vi.stubGlobal("fetch", vi.fn(async (request: Request) => {
    const path = new URL(request.url).pathname.replace(/^\/api\/v1/, "");
    calls.push(path);
    if (request.method !== "GET") throw new Error("禁止写入");
    if (path.endsWith("/timeline")) return json({ items: [], total: 0, page: 1, size: 20 });
    return routes[path]?.() ?? json({ detail: "受限对象" }, 404);
  }));
  app = mount(EquipmentDetailView, {
    global: { plugins: [pinia, router, registerAuthDirective, ElementPlus, [VueQueryPlugin, { queryClient: cache }]] },
  });
  await vi.waitFor(() => expect(plate()).toContain(pump.equipCode));
  await flushPromises();
}

afterEach(() => {
  app?.unmount();
  cache?.clear();
  registerMenuRoutes([]);
  vi.unstubAllGlobals();
});

it("WP-2.8 W03 / Q-508：核对当前实物技术资料，区分停用、零和缺失", async () => {
  await open();
  await vi.waitFor(() => expect(plate()).toContain("CP-09（已停用）"));
  expect(plate()).toContain("设备分类离心泵");
  expect(plate()).toContain("制造商试验泵厂");
  expect(plate()).toContain("设计位号D-09");
  expect(plate()).toContain("资产分类编码F-08");
  expect(plate()).toContain("动密封点数0");
  expect(plate()).toContain("静密封点数未提供");
  expect(plate()).toContain("当前位号未安装");
  expect(plate()).not.toMatch(/受限|00000000-/);
  expect(reads().sort()).toEqual([category, model, maker].sort());
  expect(vi.mocked(fetch).mock.calls.every(([request]) => request instanceof Request && request.method === "GET")).toBe(true);
});

it.each([
  { permissions: [view], expected: [] },
  { permissions: [view, classify], expected: [category] },
  { permissions: [view, catalog], expected: [maker] },
])("AC-AUTHZ-008：仅访问独立授权的目录 $permissions", async ({ permissions, expected }) => {
  await open({}, permissions);
  expect(reads()).toEqual(expected);
  expect(plate()).toContain("设备型号无查看权限");
  expect(plate()).not.toMatch(/CP-09|00000000-/);
});

it("设备未登记厂家时不借用型号厂家，也不请求其详情", async () => {
  await open({ [detail]: () => json({ ...pump, manufacturerId: null }) });
  expect(plate()).toContain("制造商未登记");
  expect(plate()).toContain("CP-09");
  expect(reads().sort()).toEqual([category, model].sort());
});

it("拒绝跨域分类、错类或错厂型号、错对象厂家及标识符冒充名称", async () => {
  let attempt = 0;
  await open({
    [category]: () => json({ ...classRow, domainCode: "B" }),
    [model]: () => json({ ...modelRow, ...(++attempt === 1 ? { classId: uuid(6) } : { manufacturerId: uuid(7) }) }),
    [maker]: () => json(attempt > 1 ? { ...makerRow, name: uuid(4) } : { ...makerRow, id: uuid(5) }),
  });
  expect(plate()).not.toMatch(/离心泵|CP-09|试验泵厂/);
  expect(plate().match(/无法核对/g)).toHaveLength(3);
  const retry = (label: string) => app.findAll(".nameplate dd button")
    .find(button => button.attributes("aria-label") === "重新读取" + label)!.trigger("click");
  await retry("设备型号");
  await vi.waitFor(() => expect(attempt).toBe(2));
  await retry("制造商");
  await flushPromises();
  expect(plate()).not.toMatch(/离心泵|CP-09|试验泵厂|00000000-/);
});

it("403、404 不回显对象，单项故障仅重试失败项", async () => {
  let failed = true;
  await open({
    [category]: () => json({ detail: "受限分类" }, 404),
    [maker]: () => json({ detail: "受限厂家" }, 403),
    [model]: () => failed ? json({ detail: "受限型号" }, 503) : json(modelRow),
  });
  expect(plate()).toContain("设备分类无可见记录");
  expect(plate()).toContain("制造商无查看权限");
  expect(plate()).toContain("设备型号读取失败");
  expect(plate()).not.toMatch(/受限|00000000-/);
  failed = false;
  await app.get(".nameplate dd button").trigger("click");
  await vi.waitFor(() => expect(plate()).toContain("CP-09"));
  expect(reads().sort()).toEqual([category, model, maker, model].sort());
});

it("换实物、原引用换版本及撤权均隔离迟到响应，切换账号重新核对父档案", async () => {
  const second = ledger + "/" + uuid(7);
  let version = 1;
  const pending: ((value: Response) => void)[] = [];
  await open({
    [second]: () => json({ ...pump, id: uuid(7), name: "现装泵", version }),
    [model]: () => new Promise(resolve => pending.push(resolve)),
  });
  await router.push(second);
  await vi.waitFor(() => expect(pending).toHaveLength(2));
  version++;
  await cache.invalidateQueries({ queryKey: ["asset", "equipment", uuid(7)] });
  await vi.waitFor(() => expect(pending).toHaveLength(3));
  pending[0]!(json(modelRow));
  pending[1]!(json(modelRow));
  await flushPromises();
  expect(plate()).toContain("现装泵");
  expect(plate()).not.toContain("CP-09");
  useAuthStore().setUser({ ...user, permissions: [view] });
  pending[2]!(json(modelRow));
  await vi.waitFor(() => expect(plate()).toContain("设备型号无查看权限"));
  expect(plate()).not.toMatch(/试验泵厂|离心泵|CP-09/);
  const before = calls.length;
  useAuthStore().setUser({ ...user, id: uuid(6) });
  await vi.waitFor(() => expect(plate()).toContain("试验泵厂"));
  expect(calls[before]).toBe(second);
  useAuthStore().clear();
  await flushPromises();
  expect(app.text()).not.toMatch(/试验泵厂|现装泵|CP-09/);
});
