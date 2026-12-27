import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import ElementPlus from "element-plus";
import { createPinia, setActivePinia, type Pinia } from "pinia";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { registerMenuRoutes, router } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";
import { recentActions } from "@/api/recent-actions";
import AssetListView from "@/modules/asset/views/AssetListView.vue";
import AssetBack from "@/modules/asset/components/AssetBack.vue";

const id = (n: number) => "00000000-0000-4000-8000-" + String(n).padStart(12, "0");
const ledger = "/asset/equipments";
const category = { id: id(1), name: "离心泵", level: 3 };
const location = { id: id(6), name: "试验装置", nodeType: "UNIT" };
const oldPump = { id: id(2), equipCode: "EQ0000002", name: "原泵", locationId: location.id, tagNo: "P-101" };
const newPump = { ...oldPump, id: id(3), equipCode: "EQ0000003", name: "新泵", tagNo: "P-102" };
const menus = [{ code: "equipment", name: "设备台账", routePath: ledger, children: [] }];
const user = { id: id(4), permissions: ["asset:equipment:view", "asset:class:view", "asset:location:view"], menus };
const versionId = id(5);
const precise = "9007199254740993.000100";
const power = { fieldPath: "power", label: "功率", dataType: "NUMBER", unitCode: "kW", searchable: true,
  listable: true, operators: ["eq", "gte", "between"], options: {} };
const fields = [
  power, { ...power, fieldPath: "outlet", label: "出口压力", unitCode: "MPa" },
  { ...power, fieldPath: "designPressure.shell", label: "设计压力（壳程）", unitCode: "MPa" },
  { ...power, fieldPath: "designPressure.tube", label: "设计压力（管程）", unitCode: "MPa" },
  { ...power, fieldPath: "variable", label: "变频", dataType: "BOOLEAN", unitCode: null, operators: ["is_true", "is_false"] },
  { ...power, fieldPath: "memo", label: "备注", dataType: "TEXT", unitCode: null, listable: false, operators: ["contains"] },
  { ...power, fieldPath: "grade", label: "等级", dataType: "ENUM", unitCode: null, options: { A: "一级" },
    searchable: false, operators: [] },
];
const row = { equipment: newPump, values: { power: "10.00", outlet: "0", variable: "false", grade: "A",
  "designPressure.tube": precise, "designPressure.shell": "1.2500" } };
const original = { equipment: oldPump, values: { power: "10.00" } };
const page = { versionId, fields, items: [{ equipment: oldPump, values: {} }], page: 1, total: 21, size: 20 };
const endpoint = "/api/v1/asset/equipments/ledger/search";
let app: VueWrapper;
let cache: QueryClient;
let pinia: Pinia;
let posts: string[];
let unexpected: string[];
let respond: () => Promise<Response> | Response;
let selected: () => Response;

function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
}
function render() {
  app = mount(AssetListView, { props: { kind: "equipment" },
    global: { plugins: [pinia, router, ElementPlus, [VueQueryPlugin, { queryClient: cache }]] } });
}
function control(label: string) {
  return app.get('[aria-label="' + label + '"]');
}
function button(text: string) {
  return app.findAll("button").find((item) => item.text() === text)!;
}
async function open() {
  render();
  await vi.waitFor(() => expect(app.text()).toContain("已选"));
  await flushPromises();
  await vi.waitFor(() => expect(posts).toHaveLength(1));
  await vi.waitFor(() => expect(app.text()).toContain("参数筛选"));
}
async function condition(field: string, op: string, value?: string) {
  await button("添加条件").trigger("click");
  const n = app.findAll('[aria-label^="筛选参数 "]').length;
  await control("筛选参数 " + n).setValue(field);
  await control("比较方式 " + n).setValue(op);
  if (value !== undefined) await control("条件值 " + n).setValue(value);
}
async function apply() {
  await app.get('form[aria-label="台账参数"]').trigger("submit");
  await flushPromises();
}

beforeEach(async () => {
  posts = [];
  unexpected = [];
  selected = () => json(category);
  respond = () => json(page);
  cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  pinia = createPinia();
  setActivePinia(pinia);
  useAuthStore().setUser({ ...user, permissions: [...user.permissions] });
  registerMenuRoutes(menus);
  await router.push("/");
  await router.push(ledger + "?classId=" + category.id);
  vi.stubGlobal("fetch", async (request: Request) => {
    const url = new URL(request.url);
    if (url.pathname === endpoint && request.method === "POST" && !url.search) {
      posts.push(await request.text());
      return respond();
    }
    if (request.method === "GET") {
      if (url.pathname.endsWith("/classes/tree")) return json([category]);
      if (/\/classes\/[0-9a-f-]+$/.test(url.pathname)) return selected();
      if (url.pathname.endsWith("/locations/tree")) return json([location]);
      if (url.pathname.endsWith("/locations/" + location.id)) return json(location);
      if (url.pathname.endsWith("/equipments/ledger")) return json({ ...page, items: [] });
    }
    unexpected.push(url.pathname);
    return json({}, 404);
  });
});
afterEach(() => {
  app.unmount();
  cache.clear();
  registerMenuRoutes([]);
  vi.unstubAllGlobals();
  expect(unexpected).toEqual([]);
});

describe("AC-ATTR-002 W02 跨版本台账", () => {
  it("选可见子类才取字段，两版泵查同功率，出口压力零与缺值分开，按服务端次序分侧显示", async () => {
    await open();
    expect(JSON.parse(posts[0]!)).toEqual({ classId: category.id, page: 1, size: 20 });
    await condition("power", "eq", "10.00");
    expect(control("筛选参数 1").text()).not.toContain("等级");
    expect(control("比较方式 1").text()).not.toContain("小于");
    expect(app.text()).not.toContain("显示备注");
    expect(app.find('[aria-label="显示备注"]').exists()).toBe(false);
    const columns = fields.filter((f) => f.listable);
    for (const f of columns) await control("显示" + f.label).setValue(true);
    await button("添加排序").trigger("click");
    expect(control("排序参数 1").text()).not.toContain("备注");
    await control("排序参数 1").setValue("grade");
    await control("排序方向 1").setValue("desc");
    respond = () => json({ ...page, items: [row, original] });
    await apply();
    await vi.waitFor(() => expect(app.findAll("tbody tr")).toHaveLength(2));
    expect(JSON.parse(posts[1]!)).toEqual({ classId: category.id, page: 1, size: 20, versionId,
      condition: { all: [{ fact: "equipment.attr.power", op: "eq", value: 10 }] },
      columns: columns.map((f) => f.fieldPath), sort: ["grade,desc"] });
    const rows = app.findAll("tbody tr");
    expect(rows[0]!.findAll("td").slice(-6).map((cell) => cell.text())).toEqual(
      ["10.00", "0", "1.2500", precise, "否", "一级"]);
    expect(rows[1]!.text()).toContain("未填写或不适用");
    expect(rows[1]!.get("a").attributes("href")).toBe(ledger + "/" + oldPump.id);
    expect(app.get("thead").text()).toContain("设计压力（管程）");
    expect(app.get("thead").text()).toContain("MPa");
    expect(app.text()).toContain("21 台");
  });

  it("大数区间原样发送，false 无 value，翻页进实物后按原条件重查，条件不进地址、操作记录或持久存储", async () => {
    await open();
    await condition("designPressure.tube", "between", "0");
    await control("上限 1").setValue(precise);
    await condition("variable", "is_false");
    await control("显示设计压力（管程）").setValue(true);
    respond = () => json({ ...page, items: [{ ...row, values: { "designPressure.tube": precise } }] });
    await apply();
    await vi.waitFor(() => expect(app.text()).toContain(precise));
    expect(posts[1]).toContain('"value":[0,' + precise + ']');
    expect(JSON.parse(posts[1]!).condition.all).toEqual([
      { fact: "equipment.attr.designPressure.tube", op: "between", value: [0, JSON.parse(precise)] },
      { fact: "equipment.attr.variable", op: "is_false" },
    ]);
    respond = () => json({ ...page, page: 2, items: [{ equipment: oldPump, values: {} }] });
    await control("下一页").trigger("click");
    await vi.waitFor(() => expect(app.text()).toContain("EQ0000002"));
    expect(JSON.parse(posts[2]!).page).toBe(2);
    expect(posts[2]).toContain('"value":[0,' + precise + ']');
    await app.get("tbody a").trigger("click");
    await vi.waitFor(() => expect(router.currentRoute.value.path).toBe(ledger + "/" + oldPump.id));
    app.unmount();
    app = mount(AssetBack, { props: { kind: "equipment" }, global: { plugins: [router] } });
    await app.get("[data-return]").trigger("click");
    await vi.waitFor(() => expect(router.currentRoute.value.path).toBe(ledger));
    app.unmount();
    render();
    await vi.waitFor(() => expect(app.text()).toContain("EQ0000002"));
    expect(posts[3]).toBe(posts[2]);
    expect((control("上限 1").element as HTMLInputElement).value).toBe(precise);
    expect(JSON.stringify([window.location.href, router.currentRoute.value.fullPath, history.state,
      localStorage, sessionStorage, recentActions()])).not.toContain(precise);
  });

  it("409 只重新取字段，单位变化撤下旧值，用户确认前不展示新结果，不套用旧条件", async () => {
    await open();
    await condition("power", "eq", "10.123");
    await control("显示功率").setValue(true);
    respond = () => json({ ...page, items: [original] });
    await apply();
    await vi.waitFor(() => expect(app.get("tbody").text()).toContain("10.00"));
    const changed = { ...page, versionId: id(10), fields: [{ ...power, unitCode: "MW" }] };
    respond = () => posts.length === 3 ? json({ detail: "内部错误描述" }, 409) : json(changed);
    await button("刷新").trigger("click");
    await vi.waitFor(() => expect(posts).toHaveLength(4));
    await vi.waitFor(() => expect(app.text()).toContain("模板已变化"));
    expect(JSON.parse(posts[3]!)).toEqual({ classId: category.id, page: 1, size: 20 });
    expect(app.text()).toContain("MW");
    expect(app.find("tbody").exists()).toBe(false);
    expect(app.html()).not.toMatch(/10\.123|10\.00|内部错误描述|kW/);
    await apply();
    await vi.waitFor(() => expect(app.text()).toContain("EQ0000002"));
    expect(JSON.parse(posts[4]!)).toEqual({ classId: category.id, page: 1, size: 20, versionId: id(10) });
  });

  it("切换历史、分类、账号及失权后不再沿用条件和迟到结果", async () => {
    await open();
    await condition("power", "eq", "10.00");
    let resolve!: (value: Response) => void;
    respond = () => new Promise((done) => { resolve = done; });
    await apply();
    await vi.waitFor(() => expect(posts).toHaveLength(2));
    await app.get('.ledger-filters input[type="checkbox"]').setValue(true);
    await vi.waitFor(() => expect(router.currentRoute.value.query.history).toBe("true"));
    resolve(json({ ...page, items: [{ equipment: newPump, values: {} }] }));
    await flushPromises();
    expect(app.text()).not.toMatch(/参数筛选|EQ0000003/);
    expect(posts).toHaveLength(2);
    respond = () => json(page);
    await app.get('.ledger-filters input[type="checkbox"]').setValue(false);
    await vi.waitFor(() => expect(app.text()).toContain("参数筛选"));
    expect(posts[2]).toBe(posts[0]);
    await condition("power", "eq", precise);
    await apply();
    await vi.waitFor(() => expect(posts[3]).toContain('"value":' + precise));
    useAuthStore().setUser({ ...user, id: id(20) });
    await vi.waitFor(() => expect(posts[4]).toBe(posts[0]));
    expect(app.find('[aria-label="条件值 1"]').exists()).toBe(false);
    useAuthStore().setUser({ ...user, permissions: ["asset:equipment:view"] });
    await flushPromises();
    expect(app.text()).not.toMatch(/参数筛选|离心泵|EQ0000002/);
    expect(posts).toHaveLength(5);
    useAuthStore().setUser({ ...user, permissions: ["asset:class:view"] });
    await flushPromises();
    expect(posts).toHaveLength(5);
  });

  it("非法数值不请求，单点大数与文本、枚举、日期、北京时间分别传输，排序不必展示", async () => {
    const extra = [
      { ...power, fieldPath: "state", label: "类别", unitCode: null, dataType: "ENUM",
        options: { A: "甲类", B: "乙类" }, operators: ["in"] },
      { ...power, fieldPath: "date", label: "出厂日", unitCode: null, dataType: "DATE", operators: ["before"] },
      { ...power, fieldPath: "at", label: "记录时间", unitCode: null, dataType: "DATETIME", operators: ["after"] },
    ];
    respond = () => json({ ...page, fields: [...fields, ...extra] });
    await open();
    await condition("power", "eq", "1.2.3");
    await apply();
    expect(app.text()).toContain("十进制");
    expect(posts).toHaveLength(1);
    await control("条件值 1").setValue(precise);
    await condition("memo", "contains", precise);
    await condition("state", "in", "A");
    await button("加一项").trigger("click");
    await control("条件值 3 第2项").setValue("B");
    await condition("date", "before", "2026-12-27");
    await condition("at", "after", "2026-12-27T09:10");
    await button("添加排序").trigger("click");
    await control("排序参数 1").setValue("grade");
    await button("添加排序").trigger("click");
    await control("排序参数 2").setValue("designPressure.shell");
    await apply();
    await vi.waitFor(() => expect(posts).toHaveLength(2));
    expect(posts[1]).toContain('"value":' + precise);
    const request = JSON.parse(posts[1]!);
    expect(request.columns).toBeUndefined();
    expect(request.sort).toEqual(["grade,asc", "designPressure.shell,asc"]);
    expect(request.condition.all.slice(1)).toEqual([
      { fact: "equipment.attr.memo", op: "contains", value: precise },
      { fact: "equipment.attr.state", op: "in", value: ["A", "B"] },
      { fact: "equipment.attr.date", op: "before", value: "2026-12-27" },
      { fact: "equipment.attr.at", op: "after", value: "2026-12-27T09:10+08:00" },
    ]);
  });

  it("换子类不传旧条件，同版改单位或错版的回执不能覆盖原义", async () => {
    await open();
    await condition("outlet", "eq", "0");
    await control("显示出口压力").setValue(true);
    await apply();
    await vi.waitFor(() => expect(posts[1]).toContain('"value":0'));
    selected = () => json({ id: id(91), level: 3, name: "往复泵" });
    const other = { ...page, versionId: id(92), fields: [power] };
    respond = () => json(other);
    await router.replace(ledger + "?classId=" + id(91));
    await vi.waitFor(() => expect(posts).toHaveLength(3));
    expect(JSON.parse(posts[2]!)).toEqual({ classId: id(91), size: 20, page: 1 });
    await vi.waitFor(() => expect(app.text()).toContain("参数筛选"));
    expect(app.text()).not.toContain("出口压力");
    respond = () => json({ ...other, fields: [{ ...power, unitCode: "MW" }] });
    await button("刷新").trigger("click");
    await vi.waitFor(() => expect(app.text()).toContain("无法核对"));
    expect(app.text()).not.toMatch(/MW|kW|EQ0000002/);
    respond = () => json(other);
    await button("重新读取").trigger("click");
    await vi.waitFor(() => expect(app.text()).toContain("确认并查询"));
    respond = () => json({ ...other, versionId: id(93) });
    await apply();
    await vi.waitFor(() => expect(app.text()).toContain("无法核对"));
    expect(app.find("tbody").exists()).toBe(false);
  });

  it("账号切换后迟到的旧版冲突不能替新账号换字段", async () => {
    await open();
    let finish!: (result: Response) => void;
    respond = () => new Promise((done) => { finish = done; });
    await condition("power", "eq", precise);
    await apply();
    await vi.waitFor(() => expect(posts).toHaveLength(2));
    respond = () => json({ ...page, fields: [{ ...power, label: "新账号字段" }], versionId: id(99) });
    useAuthStore().setUser({ ...user, id: id(8) });
    await vi.waitFor(() => expect(app.text()).toContain("新账号字段"));
    finish(json({}, 409));
    await flushPromises();
    expect(posts).toHaveLength(3);
    expect(posts[2]).toBe(posts[0]);
    expect(app.text()).not.toMatch(/模板已变化|出口压力/);
    expect(app.text()).toContain("新账号字段");
  });

  it.each([403, 404])("分类不可见时不取字段，%i 不披露旧资料或错误体", async (status) => {
    selected = () => json({ detail: "隐藏" }, status);
    render();
    await vi.waitFor(() => expect(app.text()).toContain("重新读取"));
    expect(posts).toHaveLength(0);
    expect(app.text()).not.toContain("隐藏");
    selected = () => json(category);
    await button("重新读取").trigger("click");
    await vi.waitFor(() => expect(app.text()).toContain("参数筛选"));
    respond = () => json({ detail: "隐藏" }, status);
    await button("刷新").trigger("click");
    await vi.waitFor(() => expect(posts).toHaveLength(2));
    await flushPromises();
    expect(app.text()).not.toMatch(/隐藏|参数筛选|EQ0000002/);
  });

  it("未绑定模板保留台账，切换至上级分类不请求参数", async () => {
    respond = () => json({ ...page, versionId: null, fields: [] });
    render();
    await vi.waitFor(() => expect(app.text()).toContain("EQ0000002"));
    expect(app.text()).not.toContain("添加条件");
    selected = () => json({ id: id(19), name: "大类", level: 1 });
    await router.replace(ledger + "?classId=" + id(19));
    await vi.waitFor(() => expect(app.text()).toContain("大类"));
    expect(posts).toHaveLength(1);
  });

  it.each([
    { ...page, page: 2 }, { ...page, fields: [...fields, power] }, { ...page, items: [row] },
    { ...page, items: [{ equipment: { ...oldPump, installationId: id(8) }, values: {} }] },
  ])("拒绝错页、重复字段、未选参数或历史安装行 %#", async (bad) => {
    respond = () => json(bad);
    render();
    await vi.waitFor(() => expect(app.text()).toContain("无法核对"));
    expect(app.text()).not.toMatch(/参数筛选|EQ0000002|EQ0000003/);
  });
});
