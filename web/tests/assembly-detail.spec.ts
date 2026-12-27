import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import { createPinia, setActivePinia } from "pinia";
import ElementPlus from "element-plus";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { registerMenuRoutes, router } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";
import AssetListView from "@/modules/asset/views/AssetListView.vue";

const id = (n: number) => "00000000-0000-4000-8000-" + String(n).padStart(12, "0");
const path = "/asset/equipments";
const menus = [{ code: "equipment", name: "设备台账", routePath: path }];
const user = { id: id(20), permissions: ["asset:equipment:view", "asset:location:view", "asset:label:print"], menus };
const group = { id: id(10), name: "试验泵组", code: "GR-01", unitId: id(9), maxParallelMaint: 2 };
const main = { id: id(1), nodeType: "TAG", tagNo: "P-10", name: "泵", code: "L1", status: "ACTIVE",
  positionGroupId: group.id, unitId: group.unitId };
const sub = { id: id(2), parentId: main.id, nodeType: "SUB_TAG", relationType: "DRIVER",
  tagNo: "M-10", name: "电机", code: "L2", status: "ACTIVE", unitId: group.unitId };
const aux = { ...sub, id: id(3), tagNo: "P-11", name: "油泵", code: "L3", status: "DISABLED", relationType: "AUXILIARY" };
const other = { ...main, id: id(4), tagNo: "P-20", code: "L4", positionGroupId: undefined };
const pump = { id: id(11), tagNo: main.tagNo, name: "泵体", equipCode: "EQ0000011", locationId: main.id };
const motor = { id: id(12), tagNo: sub.tagNo, name: "泵电机", equipCode: "EQ0000012", locationId: sub.id };
const installed = { ...pump, installedAt: "2026-01-01T00:00:00Z", installationId: id(15), removedAt: "2026-02-01T00:00:00Z" };
const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
const panel = '[data-page-code="asset.assembly.detail"]';
const locate = (key: string) => panel + ' [data-locate="' + key + '"]';
let cache: QueryClient;
let app: VueWrapper;
let requests: URL[];
let children: () => Response | Promise<Response>;
let readGroup: () => Response | Promise<Response>;
let parent: () => Response;
let items: unknown[];
let pending: Promise<Response> | undefined;
const last = () => requests.filter((url) => url.pathname.endsWith("/ledger")).at(-1)?.searchParams;
const select = (locationId: string) => router.replace({ path, query: { locationId } });

beforeEach(async () => {
  cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  setActivePinia(createPinia());
  useAuthStore().setUser(user);
  registerMenuRoutes(menus);
  await router.push("/");
  requests = [];
  children = () => json([sub, aux, { ...sub, id: id(7), name: "过滤器", tagNo: "F-10", relationType: "ATTACHED" }]);
  readGroup = () => json(group);
  parent = () => json(main);
  items = [pump, motor];
  pending = undefined;
  vi.stubGlobal("fetch", async (req: Request) => {
    const url = new URL(req.url);
    requests.push(url);
    const q = url.searchParams;
    switch (req.method + " " + url.pathname.slice("/api/v1/asset/".length)) {
      case "GET locations/tree": return q.has("parentId") ? children() : json([main, other]);
      case "GET locations/" + main.id: return parent();
      case "GET locations/" + sub.id: return json(sub);
      case "GET locations/" + aux.id: return json(aux);
      case "GET locations/" + other.id: return json(other);
      case "GET position-groups/" + group.id: return readGroup();
      case "GET equipments/ledger": {
        if (pending && q.get("locationId") === main.id) return pending;
        const rows = q.get("history") === "true" ? [installed] : q.get("locationId") === sub.id ? [motor] : items;
        return json({ items: rows, page: 1, size: 20, total: rows.length });
      }
      default: throw new Error("意外请求");
    }
  });
});

function deferred() {
  let resolve!: (value: Response) => void;
  const promise = new Promise<Response>((finish) => { resolve = finish; });
  return { resolve, promise };
}

async function render(locationId = main.id, history = false) {
  await router.push({ path, query: { locationId, history: history ? "true" : undefined } });
  app = mount(AssetListView, {
    props: { kind: "equipment" }, global: { plugins: [router, ElementPlus, [VueQueryPlugin, { queryClient: cache }]] },
  });
  await vi.waitFor(() => expect(app.find(panel).exists()).toBe(true));
}

afterEach(() => {
  app?.unmount();
  cache.clear();
  registerMenuRoutes([]);
  vi.unstubAllGlobals();
  expect(requests.every((url) => url.pathname.startsWith("/api/v1/asset/"))).toBe(true);
  expect(requests.some((url) => /sameGroup|owner-history|labels|actions/.test(url.pathname))).toBe(false);
});

describe("WP-2.8 W02/W03 机组核对", () => {
  it("主位号只查一级，组名和三种附属关系分列，停用可辨，按位置编号区分当前实物", async () => {
    await render();
    await vi.waitFor(() => expect(app.get(panel).text()).toContain(group.name));
    for (const word of ["GR-01", "2 台", "驱动机", "辅机", "附属", "过滤器", "停用"]) {
      expect(app.get(panel).text()).toContain(word);
    }
    expect(app.get(panel).text()).not.toMatch(/运行|备用|P-20/);
    expect(requests.filter((u) => u.searchParams.has("parentId")).map((u) => u.searchParams.get("parentId"))).toEqual([main.id]);
    expect(app.findAll("tbody tr")[0]?.text()).toContain("所选位置");
    expect(app.findAll("tbody tr")[1]?.text()).toContain("下级位置");
    await app.get('[aria-label="勾选 L1"]').setValue(true);
    await app.get('[aria-label="勾选 EQ0000011"]').setValue(true);
    expect(app.findAll("input:checked")).toHaveLength(2);
    await app.get(locate(sub.id)).trigger("click");
    await vi.waitFor(() => expect(last()?.get("locationId")).toBe(sub.id));
    await vi.waitFor(() => expect(app.get(locate(main.id)).text()).toContain("P-10"));
    expect(app.get(panel).text()).toContain("上级");
    expect(app.get(panel).text()).toContain("驱动机");
    expect(app.get(panel).text()).toContain("未分组");
    expect(app.get(panel).text()).not.toContain(group.name);
    expect(app.findAll("input:checked")).toHaveLength(0);
    expect(app.find("dialog[open]").exists()).toBe(false);
    expect(app.get("tbody a").attributes("href")).toBe(path + "/" + motor.id);
    await app.get(locate(main.id)).trigger("click");
    await vi.waitFor(() => expect(last()?.get("locationId")).toBe(main.id));
  });

  it("从历史转查当前安装，保留已查词和未提交稿，不带历史段进入实物", async () => {
    await render(main.id, true);
    expect(app.get("tbody tr").text()).toContain("已拆下");
    expect(app.get("tbody tr").text()).not.toContain("所选位置");
    await app.get("form input").setValue("泵");
    await app.get("form").trigger("submit");
    await vi.waitFor(() => expect(last()?.get("q")).toBe("泵"));
    await app.get("form input").setValue("草稿");
    await app.get(locate(sub.id)).trigger("click");
    await vi.waitFor(() => expect(last()?.get("locationId")).toBe(sub.id));
    expect(last()?.get("q")).toBe("泵");
    expect(last()?.get("history")).toBe("false");
    expect((app.get("form input").element as HTMLInputElement).value).toBe("草稿");
    await vi.waitFor(() => expect(app.get("tbody a").attributes("href")).toBe(path + "/" + motor.id));
    expect(app.get("tbody tr").text()).toContain("所选位置");
  });

  it("没有可见关系不补组员，不向上遍历", async () => {
    children = () => json([]);
    await render(other.id);
    await vi.waitFor(() => expect(app.get(panel).text()).toContain("暂无可查看的附属位号"));
    expect(requests.some((url) => url.pathname.includes("position-groups"))).toBe(false);
  });

  it.each(["错组", "错装置", "404"])("%s 时收起组信息，保留独立可见关系", async (mode) => {
    readGroup = () => mode === "404" ? json({ detail: "隐藏内容" }, 404)
      : json({ ...group, name: "隐藏内容", ...(mode === "错组" ? { id: id(19) } : { unitId: id(18) }) });
    await render();
    await vi.waitFor(() => expect(app.get(panel).text()).toContain("主备组暂不可用"));
    expect(app.text()).not.toContain("隐藏内容");
    expect(app.get(locate(sub.id)).text()).toContain("电机");
  });

  it.each(["错上级", "404"])("%s 不展示上级资料，仍可识别已选停用位号", async (mode) => {
    parent = () => mode === "404" ? json({ detail: "不可见" }, 404) : json({ ...main, name: "不可见", id: other.id });
    await render(aux.id);
    await vi.waitFor(() => expect(app.get(panel).text()).toContain("上级位号暂不可用"));
    expect(app.get(panel).text()).toContain("停用");
    expect(app.text()).not.toContain("不可见");
    expect(app.find(locate(main.id)).exists()).toBe(false);
  });

  it("错挂子位号和错配详情不产生定位入口", async () => {
    children = () => json([{ ...sub, parentId: other.id, name: "错误子项" }]);
    await render();
    await vi.waitFor(() => expect(app.get(panel).text()).toContain("附属位号暂不可用"));
    expect(app.text()).not.toContain("错误子项");
    parent = () => json({ ...other, name: "错误详情" });
    await cache.invalidateQueries({ queryKey: ["asset", "ledger-node"] });
    await vi.waitFor(() => expect(app.find(panel).exists()).toBe(false));
    expect(app.text()).not.toContain("错误详情");
  });

  it("当前台账误回安装历史时不提供当前实物链接", async () => {
    items = [installed];
    await render();
    await vi.waitFor(() => expect(app.text()).toContain("未能核对当前安装"));
    expect(app.find("tbody a").exists()).toBe(false);
    expect(app.find("tbody input").exists()).toBe(false);
    expect(app.get("tbody").text()).not.toMatch(/所选位置|下级位置|EQ0000011/);
  });

  it("混入历史行时仅该行不可核对，保留同页已核实的实物", async () => {
    items = [installed, motor];
    await render();
    await vi.waitFor(() => expect(app.findAll("tbody tr")).toHaveLength(2));
    expect(app.get("tbody tr").text()).toContain("未能核对当前安装");
    expect(app.findAll("tbody a")).toHaveLength(1);
    expect(app.get("tbody a").attributes("href")).toBe(path + "/" + motor.id);
    expect(app.findAll("tbody input")).toHaveLength(1);
    expect(app.get("tbody input").attributes("aria-label")).toBe("勾选 EQ0000012");
  });

  it("切换、撤权后迟到的组与子位号不回填", async () => {
    const late = deferred();
    const delayed = deferred();
    children = () => late.promise;
    readGroup = () => delayed.promise;
    await render();
    await vi.waitFor(() => expect(requests.some((url) => url.pathname.includes("position-groups"))).toBe(true));
    children = () => json([]);
    await select(other.id);
    await vi.waitFor(() => expect(app.get(panel).text()).toContain("暂无可查看的附属位号"));
    late.resolve(json([sub]));
    delayed.resolve(json(group));
    await flushPromises();
    expect(app.get(panel).text()).not.toMatch(/电机|试验泵组/);
    readGroup = () => json(group);
    await select(main.id);
    await vi.waitFor(() => expect(app.get(panel).text()).toContain(group.name));
    useAuthStore().setUser({ ...user, permissions: ["asset:equipment:view"] });
    await flushPromises();
    expect(app.find(panel).exists()).toBe(false);
    expect(app.text()).not.toContain(group.name);
    expect(app.find("tbody a").exists()).toBe(false);
  });

  it("刷新时所选位置和台账均已不可见，清空原机组、制签和实物", async () => {
    await render();
    await vi.waitFor(() => expect(app.get(panel).text()).toContain(group.name));
    await app.get('[aria-label="勾选 EQ0000011"]').setValue(true);
    pending = Promise.resolve(json({ detail: "隐藏详情" }, 404));
    parent = () => json({ detail: "隐藏详情" }, 404);
    await app.findAll("button").find((button) => button.text() === "刷新")!.trigger("click");
    await vi.waitFor(() => expect(app.text()).toContain("不存在"));
    expect(app.find(panel).exists()).toBe(false);
    expect(app.find("tbody a").exists()).toBe(false);
    expect(app.text()).not.toMatch(/隐藏详情|试验泵组|EQ0000011/);
  });

  it("快速切回原位号时必须重新查询当前安装，迟到的旧实物不能覆盖", async () => {
    const first = deferred();
    pending = first.promise;
    await render();
    await select(sub.id);
    await vi.waitFor(() => expect(last()?.get("locationId")).toBe(sub.id));
    pending = undefined;
    items = [{ ...pump, equipCode: "EQ0000033", id: id(33) }];
    await select(main.id);
    first.resolve(json({ items: [pump], page: 1, size: 20, total: 1 }));
    await vi.waitFor(() => expect(app.get("tbody a").attributes("href")).toBe(path + "/" + id(33)));
    await flushPromises();
    expect(app.text()).not.toContain("EQ0000011");
    expect(app.text()).toContain("EQ0000033");
  });
});
