import { mount, type VueWrapper } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia, setActivePinia } from "pinia";
import { h } from "vue";
import ElementPlus from "element-plus";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { CurrentUser } from "@/api/auth";
import { registerAuthDirective } from "@/app/directives/auth";
import { registerMenuRoutes, router } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";
import { eventLabel, statusChange } from "@/modules/asset/history-display";
import EquipmentDetailView from "@/modules/asset/views/EquipmentDetailView.vue";
import ChangeDetailView from "@/modules/asset/views/ChangeDetailView.vue";

const pump = "00000000-0000-4000-8000-000000000101";
const former = "00000000-0000-4000-8000-000000000102";
const replacement = "00000000-0000-4000-8000-000000000103";
const site = "00000000-0000-4000-8000-000000000104";
const otherSite = "00000000-0000-4000-8000-000000000105";
const change = "00000000-0000-4000-8000-000000000106";
const other = "00000000-0000-4000-8000-000000000107";
const ledger = "/asset/equipments";
const detail = ledger + "/" + pump;
const origin = ledger + "?locationId=" + site + "&history=true&page=2";
const selected = detail + "?installationId=" + former;
const position = {
  id: former, equipmentId: pump, locationId: site, tagNo: "P-101",
  installedAt: "2026-09-01T00:00:00Z", removedAt: "2026-10-01T00:00:00Z",
};
const current = {
  id: other, equipmentId: pump, locationId: otherSite, tagNo: "P-203",
  installedAt: position.removedAt,
};
const archive = { id: pump, equipCode: "EQ0000001", name: "循环泵", locationId: otherSite,
  tagNo: "P-203", useStatus: "STANDBY", techStatus: "GOOD", version: 8 };
const events = ["INSTALL", "TRANSFER", "REMOVE"].map((eventType, index) => ({
  id: String(index), equipmentId: pump, locationId: eventType === "REMOVE" ? site : otherSite,
  eventType, title: "同一变动申请", occurredAt: current.installedAt,
  sourceDocType: "EQUIP_CHANGE", sourceDocId: change,
}));
const permissions = ["asset:equipment:view", "asset:location:view", "asset:change:view"];
const menus = [ledger, "/asset/changes"].map((routePath) => ({
  code: routePath, name: routePath, routePath, children: [],
}));
const calls: URL[] = [];
let view: VueWrapper | undefined;
let cache: QueryClient;

function json(data: unknown, status = 200): Response {
  return new Response(JSON.stringify(data), { status, headers: { "Content-Type": "application/json" } });
}
function page(items: unknown[], currentPage = 1, total = items.length) {
  return json({ items, page: currentPage, size: 20, total });
}

async function open(
  path: string, grants = permissions, exact: () => Response = () => page([position]),
  currentArchive: () => Response = () => json(archive),
  timeline: (url: URL) => Response = () => page(events), routeViews = false,
) {
  const pinia = createPinia();
  setActivePinia(pinia);
  const auth = useAuthStore(pinia);
  auth.setUser({ username: "fixture", permissions: grants, menus } as CurrentUser);
  registerMenuRoutes(menus);
  await router.push(grants.includes("asset:location:view") ? origin : ledger);
  await router.push(path);
  cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  vi.stubGlobal("fetch", vi.fn(async (request: Request) => {
    const url = new URL(request.url);
    calls.push(url);
    const endpoint = url.pathname.replace(/^\/api\/v1/, "");
    if (endpoint === detail) return currentArchive();
    if (endpoint === detail + "/timeline") return timeline(url);
    if (routeViews && endpoint === "/asset/changes/" + change) return json({
      id: change, docNo: "DEMO-CHANGE-1", changeType: "TRANSFER", equipmentId: pump, version: 1,
      status: "DONE", availableActions: [],
    });
    if (endpoint === detail + "/installations") {
      if (url.searchParams.has("installationId")) return exact();
      return url.searchParams.get("page") === "2" ? page([position], 2, 21) : page([current], 1, 21);
    }
    throw new Error("不应从位置反查其他实物：" + endpoint);
  }));
  const screen = routeViews ? { setup: () => () => h(router.currentRoute.value.name === "asset-change-detail"
    ? ChangeDetailView : EquipmentDetailView) } : EquipmentDetailView;
  view = mount(screen, {
    global: { plugins: [pinia, router, registerAuthDirective, ElementPlus, [VueQueryPlugin, { queryClient: cache }]] },
  });
  return view;
}

afterEach(() => {
  view?.unmount();
  view = undefined;
  cache?.clear();
  registerMenuRoutes([]);
  calls.length = 0;
  vi.unstubAllGlobals();
});

describe("W03 实物档案与安装位置", () => {
  it("AC-ASSET-009：按实物和所选安装读取，主档、安装与变动分开，返回原筛选页", async () => {
    const app = await open(selected);
    await vi.waitFor(() => expect(app.text()).toContain("同一变动申请"));
    const past = app.get("[data-selected-installation]").text();
    expect(past).toContain("P-101");
    expect(past).toContain("EQ0000001");
    expect(past).toContain("2026-09-01 08:00");
    expect(past).toContain("2026-10-01 08:00");
    expect(past).not.toContain("备用");
    expect(app.get(".nameplate h2").text()).toContain("P-203");
    expect(app.get(".nameplate").text()).toContain("备用");
    expect(app.get("[data-selected-installation] a").attributes("href")).toBe(ledger + "?locationId=" + site);
    const line = app.get("[data-equipment-events]");
    expect(line.text()).toContain("拆下");
    expect(line.text()).toContain("调拨");
    expect(line.text()).toContain("安装");
    expect(line.get("a").attributes("href")).toBe("/asset/changes/" + change);
    expect(app.text()).not.toContain(site);
    await vi.waitFor(() => expect(app.get("[data-installations]").text()).toContain("P-203"));
    await app.get('[data-installations] [aria-label="下一页"]').trigger("click");
    await vi.waitFor(() => expect(app.get("[data-installations]").text()).toContain("P-101"));
    expect(app.get("[data-selected-installation]").text()).toContain("P-101");
    expect(calls.filter((url) => url.searchParams.get("installationId") === former)).toHaveLength(1);
    expect(calls.every((url) => url.pathname.startsWith("/api/v1" + detail))).toBe(true);
    await app.get("[data-return]").trigger("click");
    await vi.waitFor(() => expect(router.currentRoute.value.fullPath).toBe(origin));
  });

  it("从履历回到原实物时恢复两栏页码和类型，并重新读取有权的记录", async () => {
    let revision = "原有";
    let accessible = true;
    const app = await open(selected, permissions, undefined, undefined, (url) => {
      if (!accessible) return json({ detail: "履历范围已撤销" }, 403);
      const type = url.searchParams.get("eventType"), currentPage = Number(url.searchParams.get("page"));
      const relevant = type ? events.filter((event) => event.eventType === type) : events;
      return page(relevant.map((event) => ({ ...event, title: revision + type + currentPage })), currentPage, 21);
    }, true);
    const line = () => app.get("[data-equipment-events]");
    const installations = () => app.get("[data-installations]");
    const historyPage2 = () => calls.filter((url) => url.pathname.endsWith("/timeline")
      && url.searchParams.get("eventType") === "REMOVE" && url.searchParams.get("page") === "2").length;

    await vi.waitFor(() => expect(installations().text()).toContain("P-203"));
    await installations().get('[aria-label="下一页"]').trigger("click");
    await vi.waitFor(() => expect(installations().text()).toContain("P-101"));
    await line().get("select").setValue("REMOVE");
    await vi.waitFor(() => expect(line().text()).toContain("原有REMOVE1"));
    await line().get('[aria-label="下一页"]').trigger("click");
    await vi.waitFor(() => expect(line().text()).toContain("原有REMOVE2"));
    expect(historyPage2()).toBe(1);

    await line().get("a").trigger("click");
    await vi.waitFor(() => expect(app.text()).toContain("DEMO-CHANGE-1"));
    expect(router.currentRoute.value.fullPath).toBe("/asset/changes/" + change);
    revision = "重读";
    const beforeInstall = calls.filter((url) => url.pathname.endsWith("/installations")
      && url.searchParams.get("page") === "2").length;
    await app.get("[data-return]").trigger("click");
    await vi.waitFor(() => expect(line().text()).toContain("重读REMOVE2"));
    await vi.waitFor(() => expect(installations().text()).toContain("P-101"));
    expect((line().get("select").element as HTMLSelectElement).value).toBe("REMOVE");
    expect(router.currentRoute.value.query.installationId).toBe(former);
    expect(historyPage2()).toBe(2);
    expect(calls.filter((url) => url.pathname.endsWith("/installations")
      && url.searchParams.get("page") === "2")).toHaveLength(beforeInstall + 1);

    await line().get("a").trigger("click");
    await vi.waitFor(() => expect(app.text()).toContain("DEMO-CHANGE-1"));
    accessible = false;
    await app.get("[data-return]").trigger("click");
    await vi.waitFor(() => expect(line().text()).toContain("当前账号没有查看权限"));
    expect(line().text()).not.toContain("重读REMOVE2");
    expect(line().find("a").exists()).toBe(false);
    expect(historyPage2()).toBe(3);
  });

  it.each([
    ["其他实物", replacement, "&historyEventPage=2&historyEventType=REMOVE"],
    ["重复页码", pump, "&historyEventPage=2&historyEventPage=3&historyEventType=REMOVE"],
    ["无效类型", pump, "&historyEventPage=2&historyEventType=RETIRED"],
    ["无效页码", pump, "&historyEventPage=0&historyEventType=REMOVE"],
  ])("履历返回参数(%s)无效时从默认范围读取", async (_, device, tail) => {
    const app = await open(detail + "?historyEquipment=" + device + "&historyInstallPage=2" + tail);
    await vi.waitFor(() => expect(app.get("[data-equipment-events]").text()).toContain("同一变动申请"));
    const line = app.get("[data-equipment-events]");
    expect((line.get("select").element as HTMLSelectElement).value).toBe("");
    const timeline = calls.filter((url) => url.pathname.endsWith("/timeline"));
    expect(timeline).toHaveLength(1);
    expect(timeline[0]!.searchParams.get("page")).toBe("1");
    expect(timeline[0]!.searchParams.has("eventType")).toBe(false);
    await vi.waitFor(() => expect(app.get("[data-installations]").text()).toContain("P-203"));
    expect(calls.some((url) => url.pathname.endsWith("/installations")
      && url.searchParams.get("page") === "2")).toBe(false);
  });

  it("AC-ASSET-007：报废执行的同标题事件按服务端类型区分，只有状态事件展示状态变化", () => {
    const same = { title: "同一变动申请", attrs: { oldStatus: "PENDING_SCRAP", newStatus: "SCRAPPED" } };
    const records = ["REMOVE", "SCRAP", "USE_STATUS"].map((eventType) => ({ ...same, eventType }));
    expect(records.map(eventLabel)).toEqual(["拆下", "报废", "使用状态变更"]);
    expect(records.map(statusChange)).toEqual([undefined, undefined, "待报废 → 已报废"]);
  });

  it("AC-AUTHZ-008：只有设备查看权限时不取位置履历、不泄露位置或原单入口", async () => {
    const app = await open(detail, ["asset:equipment:view"]);
    await vi.waitFor(() => expect(app.text()).toContain("同一变动申请"));
    expect(app.text()).not.toContain(site);
    expect(app.get("[data-equipment-events]").find("a").exists()).toBe(false);
    expect(app.find("[data-new-scrap]").exists()).toBe(false);
    await router.replace(selected);
    await vi.waitFor(() => expect(app.text()).toContain("没有查看安装记录的权限"));
    expect(app.find("[data-selected-installation]").exists()).toBe(false);
    expect(calls.some((url) => url.pathname.endsWith("/installations"))).toBe(false);
  });

  it("所选记录查无匹配、属于其他实物或链接重复时不回退到当前安装", async () => {
    let missing = true;
    const app = await open(selected, permissions,
      () => missing ? page([]) : page([{ ...position, equipmentId: replacement, tagNo: "错误位置" }]));
    await vi.waitFor(() => expect(app.text()).toContain("未找到匹配的安装记录"));
    expect(app.find(".nameplate").exists()).toBe(false);
    missing = false;
    await cache.invalidateQueries({ queryKey: ["asset", "equipment", pump] });
    await vi.waitFor(() => expect(app.text()).toContain("未找到匹配的安装记录"));
    expect(app.text()).not.toContain("错误位置");
    await router.replace(selected + "&installationId=" + other);
    await vi.waitFor(() => expect(app.text()).toContain("安装记录链接无效"));
    expect(calls.some((url) => url.pathname.endsWith("/timeline"))).toBe(false);
    expect(calls.some((url) => url.pathname.includes(replacement))).toBe(false);
  });

  it("精确历史记录已经不可见时只给同实物显式入口，切到当前必须再次读授权", async () => {
    let allowed = true;
    const app = await open(selected, permissions, () => page([]),
      () => allowed ? json(archive) : json({ detail: "最新设备授权不足" }, 403));
    await vi.waitFor(() => expect(app.find("[data-open-current-equipment]").exists()).toBe(true));
    expect(app.get("[data-open-current-equipment]").attributes("href")).toBe(detail);
    expect(router.currentRoute.value.fullPath).toBe(selected);
    expect(app.find(".nameplate").exists()).toBe(false);
    expect(app.find("[data-equipment-events]").exists()).toBe(false);
    expect(calls.filter((url) => url.pathname === "/api/v1" + detail)).toHaveLength(1);
    allowed = false;
    await app.get("[data-open-current-equipment]").trigger("click");
    await vi.waitFor(() => expect(app.text()).toContain("当前账号没有查看权限"));
    expect(router.currentRoute.value.fullPath).toBe(detail);
    expect(calls.filter((url) => url.pathname === "/api/v1" + detail)).toHaveLength(2);
    expect(app.find(".nameplate").exists()).toBe(false);
    expect(app.find("[data-open-current-equipment]").exists()).toBe(false);
  });

  it("安装查询暂时失败先重试，不能借不可确认的错误展示当前跳转", async () => {
    const app = await open(selected, permissions, () => json({ detail: "服务器暂不可用" }, 503));
    await vi.waitFor(() => expect(app.text()).toContain("服务器暂不可用"));
    expect(app.find("[data-open-current-equipment]").exists()).toBe(false);
    expect(app.find(".nameplate").exists()).toBe(false);
    expect(app.findAll("button").some((button) => button.text() === "重新读取")).toBe(true);
  });

  it("历史授权失效后清空所选位号、实物和事件，保留返回入口", async () => {
    let expired = false;
    const app = await open(selected, permissions,
      () => expired ? json({ detail: "不可查看" }, 404) : page([position]));
    await vi.waitFor(() => expect(app.text()).toContain("同一变动申请"));
    expired = true;
    await cache.invalidateQueries({ queryKey: ["asset", "equipment", pump] });
    await vi.waitFor(() => expect(app.text()).toContain("记录不存在或已不在可查看的范围内"));
    expect(app.text()).not.toContain("P-101");
    expect(app.text()).not.toContain(archive.equipCode);
    expect(app.text()).not.toContain("同一变动申请");
    expect(app.find("[data-return]").exists()).toBe(true);
    expect(app.get("[data-open-current-equipment]").attributes("href")).toBe(detail);
  });
});
