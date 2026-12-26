import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import { createPinia, setActivePinia } from "pinia";
import ElementPlus from "element-plus";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { registerMenuRoutes, router } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";
import AssetListView from "@/modules/asset/views/AssetListView.vue";
import { labelTarget, validBatch } from "@/modules/asset/use-label-batch";

const id = (n: number) => "00000000-0000-4000-8000-" + String(n).padStart(12, "0");
const path = "/asset/equipments";
const menus = [{ code: "equipment", name: "设备台账", routePath: path }];
const permissions = ["asset:equipment:view", "asset:location:view", "asset:label:print"];
const user = { id: id(9), permissions, menus };
const equipment = [
  { id: id(1), name: "试验泵甲", equipCode: "EQ0000001", tagNo: "旧位号" },
  { id: id(2), name: "试验泵乙", equipCode: "EQ0000002", locationId: id(3), tagNo: "P-102" },
];
const locations = [
  { id: id(3), name: "试验位置", nodeType: "TAG", code: "Loc_A.01", tagNo: "P-102" },
  { id: id(4), name: "试验区", nodeType: "SITE", code: "Zone-B" },
];
const eq = { code: "EQUIP_LABEL", docType: "EQUIPMENT", name: "设备本体", paper: "LABEL_60X40",
  enabled: true, currentVersionId: id(7) };
const loc = { ...eq, code: "LOC_LABEL", docType: "ASSET_LOCATION", name: "位置牌", paper: "LABEL_100X70" };
const done = { id: id(5), status: "DONE", fileId: id(6) };
const json = (body: unknown, status = 200) =>
  new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
let cache: QueryClient;
let list: VueWrapper;
let calls: string[];
let posts: unknown[];
let templates: unknown[];
let job: () => Response | Promise<Response>;
let file: () => Response | Promise<Response>;
let submit: () => Response;
let items: unknown[];

beforeEach(async () => {
  // jsdom 没有原生模态层，实际焦点和遮挡另用 Chromium 走查。
  HTMLDialogElement.prototype.showModal = function () { this.open = true; };
  HTMLDialogElement.prototype.close = function () { this.open = false; };
  calls = [];
  posts = [];
  templates = [eq, loc];
  items = equipment;
  job = () => json(done);
  file = () => json({ detail: "越界详情" }, 404);
  submit = () => json({ id: id(5), status: "RUNNING" }, 202);
  cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const pinia = createPinia();
  setActivePinia(pinia);
  useAuthStore().setUser({ ...user, permissions: [...permissions] });
  registerMenuRoutes(menus);
  await router.push("/");
  await router.push(path);
  vi.stubGlobal("fetch", async (request: Request) => {
    const url = new URL(request.url);
    const route = request.method + " " + url.pathname;
    calls.push(route + url.search);
    switch (route) {
      case "GET /api/v1/asset/equipments/ledger":
        return json({ page: 1, size: 20, total: items.length, items });
      case "GET /api/v1/asset/locations/tree": return json(locations);
      case "GET /api/v1/asset/locations/" + id(3): return json(locations[0]);
      case "GET /api/v1/print/templates": return json(templates);
      case "POST /api/v1/asset/labels":
        posts.push(await request.json());
        return submit();
      case "GET /api/v1/print/jobs/" + id(5): return job();
      case "GET /api/v1/file/files/" + id(6) + "/content":
        expect(request.cache).toBe("no-store");
        return file();
      default: throw new Error("意外请求");
    }
  });
  list = mount(AssetListView, {
    props: { kind: "equipment" },
    global: { plugins: [pinia, router, ElementPlus, [VueQueryPlugin, { queryClient: cache }]] },
  });
  await vi.waitFor(() => expect(list.text()).toContain("试验泵乙"));
});
afterEach(() => {
  list.unmount();
  cache.clear();
  registerMenuRoutes([]);
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
  expect(calls.some((call) => /print\/(pdf|render|admin)/.test(call))).toBe(false);
});

function deferred() {
  let resolve!: (value: Response) => void;
  const promise = new Promise<Response>((finish) => { resolve = finish; });
  return { resolve, promise };
}
const select = (code: string) => list.get('[aria-label="勾选 ' + code + '"]').setValue(true);
const click = (key: string) => list.get('[data-action="' + key + '"]').trigger("click");
async function open(kind = "equipment") {
  await click("label-" + kind);
  await flushPromises();
}
async function create() {
  expect(list.get("[data-action=generate-labels]").attributes("disabled")).toBeDefined();
  await list.get('dialog input[type="radio"]').setValue(true);
  await click("generate-labels");
  await vi.waitFor(() => expect(posts).toHaveLength(1));
  await flushPromises();
}
describe("AC-ASSET-005 · asset.label.print", () => {
  it("拒绝空批、混批、重复编号与重复编码", () => {
    const first = labelTarget("equipment", equipment[0]!)!;
    const other = labelTarget("location", locations[0]!)!;
    expect(validBatch("equipment", [first])).toBe(true);
    expect(validBatch("equipment", [])).toBe(false);
    expect(validBatch("equipment", [first, other])).toBe(false);
    expect(validBatch("equipment", [first, { ...first, code: "EQ0000003" }])).toBe(false);
    expect(validBatch("equipment", [first, { ...first, id: id(3) }])).toBe(false);
    expect(labelTarget("location", { ...locations[0], code: undefined })).toBeUndefined();
  });
  it("任务号不匹配时不下载，旧结果不能覆盖关闭后新开的批次", async () => {
    const pending = deferred();
    job = () => pending.promise;
    await select("EQ0000001");
    await open();
    await create();
    await list.get("dialog header button").trigger("click");
    await select("EQ0000002");
    await open();
    pending.resolve(json(done));
    await flushPromises();
    expect(list.find("[data-action=download-labels]").exists()).toBe(false);
    expect(list.get<HTMLInputElement>("dialog input").element.checked).toBe(false);
    posts = [];
    job = () => json({ ...done, id: id(11) });
    await create();
    expect(list.get("dialog [role=alert]").text()).toContain("核对");
    expect(list.find("[data-action=download-labels]").exists()).toBe(false);
  });
  it("设备按勾选次序提交，旧位号不作现装，成功后仅主动下载，到期不泄露原文", async () => {
    await select("EQ0000002");
    await select("EQ0000001");
    await open();
    const text = list.get("dialog").text();
    expect(text.indexOf("EQ0000002")).toBeLessThan(text.indexOf("EQ0000001"));
    expect(text).toContain("P-102");
    expect(text).not.toContain("旧位号");
    expect(calls).toContain("GET /api/v1/print/templates?docType=EQUIPMENT");
    await create();
    expect(posts).toEqual([{ template: eq.code, paper: eq.paper, docIds: [id(2), id(1)] }]);
    expect(calls).toContain("GET /api/v1/print/jobs/" + id(5));
    expect(calls.some((v) => v.includes("/content"))).toBe(false);
    await click("download-labels");
    await vi.waitFor(() => expect(list.get("dialog").text()).toContain("到期"));
    expect(list.text()).not.toContain("越界详情");
    expect(list.find("[data-action=download-labels]").exists()).toBe(false);
  });
  it("位置内部码与位号分列，独立于同时勾选的设备，失败任务不下载", async () => {
    job = () => json({ ...done, status: "FAILED" });
    await select("EQ0000002");
    await select("Zone-B");
    await select("Loc_A.01");
    await open("location");
    const dialog = list.get("dialog");
    expect(dialog.text()).toContain("Loc_A.01");
    expect(dialog.text()).toContain("P-102");
    expect(dialog.text()).not.toContain("EQ0000002");
    expect(calls).toContain("GET /api/v1/print/templates?docType=ASSET_LOCATION");
    expect(dialog.get("input").element.checked).toBe(false);
    await create();
    expect(posts).toEqual([{ template: loc.code, paper: loc.paper, docIds: [id(4), id(3)] }]);
    expect(dialog.text()).toContain("生成失败");
    expect(dialog.find("[data-action=download-labels]").exists()).toBe(false);
  });
  it.each([[loc], [eq, eq], [{ ...eq, enabled: false }], [{ ...eq, currentVersionId: null }],
    [{ ...eq, paper: "A4" }], [{ ...eq, docType: loc.docType }]])("拒绝未发布、错配或不唯一的模板 %j", async (...results) => {
    templates = results;
    await select("EQ0000001");
    await open();
    expect(list.get("dialog").text()).toContain("未配置");
    expect(list.find("dialog input").exists()).toBe(false);
    expect(posts).toHaveLength(0);
  });
  it("筛选与权限改变清空两批，历史安装不提供设备制签", async () => {
    await select("Loc_A.01");
    await select("EQ0000001");
    await open();
    await list.get("form input").setValue("试验");
    expect(list.find("dialog").exists()).toBe(false);
    expect(list.findAll("input:checked")).toHaveLength(0);
    await list.get("form").trigger("submit");
    await vi.waitFor(() => expect(calls.some((s) => s.includes("q="))).toBe(true));
    await router.replace(path + "?history=true");
    await flushPromises();
    expect(list.find("[data-action=label-equipment]").exists()).toBe(false);
    useAuthStore().setUser({ ...user, permissions: permissions.slice(0, 2) });
    await flushPromises();
    expect(list.find("[data-action=label-location]").exists()).toBe(false);
    expect(posts).toHaveLength(0);
  });
  it("设备或位置权不足时不暴露相应入口", async () => {
    useAuthStore().setUser({ ...user, permissions: [permissions[0]!, permissions[2]!] });
    await flushPromises();
    expect(list.find("[data-action=label-location]").exists()).toBe(false);
    useAuthStore().setUser({ ...user, permissions: [permissions[1]!, permissions[2]!] });
    await flushPromises();
    expect(list.find("[data-action=label-equipment]").exists()).toBe(false);
  });
  it("拒绝混合、缺码和安装行，不能用历史行键制签", async () => {
    items = [locations[0], { ...equipment[0], equipCode: "" },
      { ...equipment[1], installationId: id(8) }, { ...locations[1], equipCode: "EQ0000004" }];
    await router.replace(path + "?locationId=" + id(3));
    await vi.waitFor(() => expect(list.findAll("tbody tr")).toHaveLength(4));
    expect(list.find("tbody input:enabled").exists()).toBe(false);
  });
  it("撤权和跨账号迟到的响应不能恢复下载", async () => {
    const pending = deferred();
    job = () => pending.promise;
    await select("EQ0000001");
    await open();
    await create();
    useAuthStore().setUser({ ...user, id: id(10) });
    pending.resolve(json(done));
    await flushPromises();
    expect(list.find("dialog").exists()).toBe(false);
    expect(list.findAll("input:checked")).toHaveLength(0);
  });
  it("下载中撤权不会保存文件", async () => {
    const pending = deferred();
    file = () => pending.promise;
    const save = vi.spyOn(HTMLAnchorElement.prototype, "click").mockImplementation(() => {});
    await select("EQ0000001");
    await open();
    await create();
    await click("download-labels");
    expect(calls.at(-1)).toContain("/content");
    useAuthStore().user!.permissions!.pop();
    pending.resolve(new Response("%PDF-1.7", { headers: { "Content-Type": "application/pdf" } }));
    await flushPromises();
    expect(save).not.toHaveBeenCalled();
    expect(list.find("dialog").exists()).toBe(false);
  });
  it.each([403, 404])("拒绝批次 %i 不泄露对象或回退通用打印", async (status) => {
    submit = () => json({ detail: "越界详情" }, status);
    await select("EQ0000001");
    await open();
    await create();
    expect(list.get("dialog [role=alert]").text()).toContain(status === 403 ? "权限" : "不可用");
    expect(list.text()).not.toContain("越界详情");
    expect(calls.some((s) => s.includes("/jobs/"))).toBe(false);
  });
});
