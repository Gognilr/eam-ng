import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia, type Pinia, setActivePinia } from "pinia";
import ElementPlus from "element-plus";
import type { Component } from "vue";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { CurrentUser } from "@/api/auth";
import { localRegisteredRoute, registerMenuRoutes, router } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";
import WorkbenchView from "@/modules/workbench/WorkbenchView.vue";
import SearchView from "@/modules/search/views/SearchView.vue";
import EquipmentDetailView from "@/modules/asset/views/EquipmentDetailView.vue";
import ChangeDetailView from "@/modules/asset/views/ChangeDetailView.vue";
import AssetListView from "@/modules/asset/views/AssetListView.vue";
import TodoListView from "@/modules/approval/views/TodoListView.vue";

const equipment = "00000000-0000-4000-8000-000000000001";
const change = "00000000-0000-4000-8000-000000000002";
const approval = "00000000-0000-4000-8000-000000000003";
const ledger = "/asset/equipments";
const changes = "/asset/changes";
const menus = ["/search", "/approval/todo", ledger, changes].map((path) => ({
  name: path, code: path, routePath: path, children: [],
}));
const user = { username: "qa", menus, permissions: ["asset:equipment:view", "asset:change:view"] } as CurrentUser;
let app: VueWrapper | undefined;
let cache: QueryClient;
let pinia: Pinia;
let requests: Request[];
let gone: boolean;
let removed: boolean;
let conflict: boolean;
let actions: string[];
let approvalFailed: boolean;
let changeDone: boolean;

function json(data: unknown, status = 200): Response {
  return new Response(JSON.stringify(data), { status, headers: { "Content-Type": "application/json" } });
}

beforeEach(async () => {
  pinia = createPinia();
  setActivePinia(pinia);
  useAuthStore(pinia).setUser(user);
  registerMenuRoutes(menus);
  await router.push("/");
  cache = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: 10_000 } } });
  requests = [];
  gone = removed = conflict = approvalFailed = changeDone = false;
  actions = [];
  vi.stubGlobal("fetch", vi.fn(async (request: Request) => {
    requests.push(request.clone());
    const { pathname, searchParams } = new URL(request.url);
    const path = pathname.replace(/^\/api\/v1/, "");
    if (path === "/notify/messages") return json({ items: [], total: 0 });
    if (path === "/approval/done") return json({ items: [{ id: approval, docTitle: "已审批的变动" }], total: 1 });
    if (path === "/approval/cc") return json({ items: [{ id: change, docTitle: "抄送的变动" }], total: 1 });
    if (path === "/approval/todo") return approvalFailed
      ? json({ detail: "审批权限已变化" }, 403)
      : json({ items: [
        { id: approval, version: 1, docId: change, docType: "EQUIP_CHANGE", docTitle: "选中的审批", availableActions: ["RETURN"] },
        { id: "another", version: 2, docId: change, docType: "EQUIP_CHANGE", docTitle: "另一项审批", availableActions: ["APPROVE"] },
      ], total: 2 });
    if (path === "/lifecycle/todos") return json(changeDone ? [] : [{
      docType: "EQUIP_CHANGE", docId: change, title: "退回的申请",
      todoType: "RETURNED", route: changes + "/" + change,
    }]);
    if (path === "/search") return json({ items: [{
      group: "EQUIPMENT", docType: "EQUIPMENT", docId: equipment,
      title: "泵 " + searchParams.get("page"), detailRoute: ledger + "/" + equipment,
    }], page: Number(searchParams.get("page")), size: 20, total: 21 });
    const record = { id: equipment, name: "循环泵", equipCode: "EQ-X", tagNo: "P-001", locationId: removed ? null : change, useStatus: removed ? "SCRAPPED" : "RUNNING" };
    if (path === ledger) return json({ items: [record], total: 21, page: Number(searchParams.get("page")), size: 20 });
    if (path === ledger + "/" + equipment) return gone ? json({ detail: "记录不存在" }, 404) : json(record);
    if (path === ledger + "/" + equipment + "/timeline") return json({
      items: [{ title: "原安装记录", occurredAt: "2026-01-01T00:10:00Z", voided: true, voidReason: "登记有误" }],
      total: 1, page: 1, size: 20,
    });
    if (path.startsWith(changes + "/" + change)) {
      if (request.method === "POST") {
        if (conflict) return json({ code: "COMMON-409-VERSION", detail: "请刷新申请" }, 409);
        changeDone = true;
        actions = [];
      }
      return json({ id: change, version: 7, docNo: "CH-01", status: "DRAFT",
        equipmentName: "循环泵", availableActions: actions.map((code) => ({ code })) });
    }
    throw new Error("未登记的测试请求：" + path);
  }));
});

afterEach(() => {
  app?.unmount();
  app = undefined;
  cache.clear();
  registerMenuRoutes([]);
  vi.unstubAllGlobals();
});

function render(view: Component, props = {}) {
  app?.unmount();
  app = mount(view, {
    props,
    global: { plugins: [pinia, router, ElementPlus, [VueQueryPlugin, { queryClient: cache }]] },
  });
  return app;
}

describe("工作台真实入口与设备查询契约", () => {
  it("AC-AUTHZ-008：只按服务端菜单登记对应列表和详情，不借搜索或首页补授权", () => {
    expect(localRegisteredRoute(ledger + "/" + equipment)).toBeDefined();
    expect(localRegisteredRoute(changes + "/" + change)).toBeDefined();
    registerMenuRoutes(menus.filter((item) => item.routePath !== changes));
    expect(localRegisteredRoute(changes + "/" + change)).toBeUndefined();
    registerMenuRoutes(menus.slice(0, 2));
    expect(localRegisteredRoute(ledger + "/" + equipment)).toBeUndefined();
  });

  it("AC-SRCH-002：从第二页打开命中，返回保留已提交条件、未提交输入和页码", async () => {
    await router.push("/search");
    const search = render(SearchView);
    await search.get('[aria-label="检索词"]').setValue("循环泵");
    await search.get("form").trigger("submit");
    await vi.waitFor(() => expect(search.text()).toContain("泵 0"));
    await search.get('[aria-label="下一页"]').trigger("click");
    await vi.waitFor(() => expect(search.text()).toContain("泵 1"));
    await search.get('[aria-label="检索词"]').setValue("待提交");
    await search.get("tbody a").trigger("click");
    await vi.waitFor(() => expect(router.currentRoute.value.path).toBe(ledger + "/" + equipment));
    expect(router.currentRoute.value.fullPath).not.toContain("待提交");
    const detail = render(EquipmentDetailView);
    await vi.waitFor(() => expect(detail.text()).toContain("原安装记录"));
    expect(detail.text()).toContain("P-001");
    expect(detail.text()).toContain("EQ-X");
    expect(detail.text()).toContain("登记有误");
    await detail.get('[data-return]').trigger("click");
    await vi.waitFor(() => expect(router.currentRoute.value.path).toBe("/search"));
    const restored = render(SearchView);
    await vi.waitFor(() => expect(restored.text()).toContain("泵 1"));
    expect((restored.get('[aria-label="检索词"]').element as HTMLInputElement).value).toBe("待提交");
    expect(requests.some((r) => new URL(r.url).searchParams.get("q") === "待提交")).toBe(false);
  });

  it("设备档案读取边界：台账按服务器分页，档案权限变化后不显示上次缓存或履历", async () => {
    await router.push(ledger);
    const list = render(AssetListView, { kind: "equipment" });
    await vi.waitFor(() => expect(list.text()).toContain("循环泵"));
    await list.get('[aria-label="下一页"]').trigger("click");
    await vi.waitFor(() => expect(requests.some((r) => new URL(r.url).searchParams.get("page") === "2")).toBe(true));
    await list.get("tbody a").trigger("click");
    await vi.waitFor(() => expect(router.currentRoute.value.path).toBe(ledger + "/" + equipment));
    const detail = render(EquipmentDetailView);
    await vi.waitFor(() => expect(detail.text()).toContain("原安装记录"));
    gone = true;
    await cache.invalidateQueries({ queryKey: ["asset", "equipment", equipment] });
    await vi.waitFor(() => expect(detail.text()).not.toContain("循环泵"));
    expect(detail.text()).not.toContain("原安装记录");
    expect(detail.text()).toContain("不存在");
  });

  it("设备报废保留旧位号时，台账和档案都不把它当作当前位置", async () => {
    removed = true;
    await router.push(ledger);
    const list = render(AssetListView, { kind: "equipment" });
    await vi.waitFor(() => expect(list.text()).toContain("循环泵"));
    expect(list.text()).toContain("未安装");
    expect(list.text()).not.toContain("P-001");
    await list.get("tbody a").trigger("click");
    await vi.waitFor(() => expect(router.currentRoute.value.path).toBe(ledger + "/" + equipment));
    const detail = render(EquipmentDetailView);
    await vi.waitFor(() => expect(detail.text()).toContain("历史位号（非当前）"));
    expect(detail.text()).toContain("P-001");
    expect(detail.get(".nameplate h2").text()).not.toContain("P-001");
    expect(detail.findAll(".nameplate dl > div").find((block) => block.text().includes("当前位号"))?.get("dd").text()).toBe("未安装");
  });

  it("AC-LC-007：相同单据各项独立显示，所选审批只显示指定任务，切换时重新读取", async () => {
    const home = render(WorkbenchView);
    await vi.waitFor(() => expect(home.text()).toContain("退回的申请"));
    await vi.waitFor(() => expect(home.text()).toContain("选中的审批"));
    expect(home.findAll(".todo-row")).toHaveLength(3);
    const item = home.findAll(".todo-row").find((row) => row.text().includes("选中的审批"));
    expect(item).toBeDefined();
    await item?.get("button").trigger("click");
    await vi.waitFor(() => expect(router.currentRoute.value.query.taskId).toBe(approval));
    const pending = render(TodoListView);
    await vi.waitFor(() => expect(pending.text()).toContain("选中的审批"));
    expect(pending.text()).not.toContain("另一项审批");
    expect(pending.text()).toContain("退回");
    expect(pending.get(".selected-todo a").attributes("href")).toBe(changes + "/" + change);
    await router.replace("/approval/todo?taskId=stale");
    await vi.waitFor(() => expect(pending.text()).toContain("不在当前待办"));
    expect(pending.text()).not.toContain("选中的审批");
    expect(pending.text()).not.toContain("另一项审批");
  });

  it("在审批待办与已办、抄送间切换，不混用不同列表的标题", async () => {
    await router.push("/approval/todo");
    const pending = render(TodoListView);
    await vi.waitFor(() => expect(pending.text()).toContain("选中的审批"));
    const tab = (name: string) => pending.findAll('[role="tab"]').find((row) => row.text() === name)!;
    await tab("我的已办").trigger("click");
    await vi.waitFor(() => expect(pending.text()).toContain("已审批的变动"));
    expect(requests.some((r) => r.url.includes("/approval/cc"))).toBe(false);
    await tab("抄送我的").trigger("click");
    await vi.waitFor(() => expect(pending.text()).toContain("抄送的变动"));
    await tab("我的待办").trigger("click");
    await router.replace("/approval/todo?taskId=" + approval);
    await vi.waitFor(() => expect(pending.get(".selected-todo").text()).toContain("选中的审批"));
  });

  it("审批后台重取失败时收回旧审批，保留仍然成功的设备变动", async () => {
    const home = render(WorkbenchView);
    await vi.waitFor(() => expect(home.text()).toContain("选中的审批"));
    approvalFailed = true;
    await cache.invalidateQueries({ queryKey: ["approval", "todo"] });
    await vi.waitFor(() => expect(home.text()).toContain("审批权限已变化"));
    expect(home.text()).not.toContain("选中的审批");
    expect(home.text()).toContain("退回的申请");
  });

  it("变动申请人操作：空动作不给草稿自行添加办理入口，撤销必须写原因并带版本，成功后移出待办", async () => {
    const home = render(WorkbenchView);
    await vi.waitFor(() => expect(home.text()).toContain("退回的申请"));
    await home.findAll(".todo-row").find((row) => row.text().includes("退回的申请"))?.get("button").trigger("click");
    await vi.waitFor(() => expect(router.currentRoute.value.path).toBe(changes + "/" + change));
    const detail = render(ChangeDetailView);
    await vi.waitFor(() => expect(detail.text()).toContain("CH-01"));
    expect(detail.find("[data-action]").exists()).toBe(false);
    actions = ["cancel", "unknown"];
    await cache.invalidateQueries({ queryKey: ["asset", "change", change] });
    await vi.waitFor(() => expect(detail.findAll("[data-action]")).toHaveLength(1));
    await detail.get('[data-action="cancel"]').trigger("click");
    await detail.get("form").trigger("submit");
    expect(requests.filter((r) => r.method === "POST")).toHaveLength(0);
    await detail.get("textarea").setValue("需要补充现场记录");
    await detail.get("form").trigger("submit");
    await vi.waitFor(() => expect(changeDone).toBe(true));
    const sent = requests.find((r) => r.method === "POST");
    expect(new URL(sent!.url).pathname).toBe("/api/v1" + changes + "/" + change + "/actions/cancel");
    expect(await sent!.json()).toEqual({ version: 7, reason: "需要补充现场记录" });
    await flushPromises();
    await router.push("/");
    const refreshed = render(WorkbenchView);
    await vi.waitFor(() => expect(refreshed.text()).toContain("选中的审批"));
    expect(refreshed.text()).not.toContain("退回的申请");
  });

  it("变动申请人操作：重提遇到版本冲突不重复提交，必须刷新核对", async () => {
    actions = ["submit"];
    conflict = true;
    await router.push(changes + "/" + change);
    const detail = render(ChangeDetailView);
    await vi.waitFor(() => expect(detail.text()).toContain("CH-01"));
    await detail.get('[data-action="submit"]').trigger("click");
    await detail.get("form").trigger("submit");
    await vi.waitFor(() => expect(detail.text()).toContain("请刷新申请"));
    expect(detail.find("form").exists()).toBe(false);
    expect(detail.find("[data-action]").exists()).toBe(false);
    expect(requests.filter((r) => r.method === "POST")).toHaveLength(1);
  });
});
