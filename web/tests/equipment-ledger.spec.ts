import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import { createPinia, setActivePinia, type Pinia } from "pinia";
import ElementPlus from "element-plus";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { registerMenuRoutes, router } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";
import type { CurrentUser } from "@/api/auth";
import AssetListView from "@/modules/asset/views/AssetListView.vue";
import AssetBack from "@/modules/asset/components/AssetBack.vue";

const ledger = "/asset/equipments";
const site = "00000000-0000-4000-a000-000000000001";
const unit = "00000000-0000-4000-a000-000000000002";
const pump = "00000000-0000-4000-a000-000000000003";
const oldPump = "00000000-0000-4000-a000-000000000004";
const newPump = "00000000-0000-4000-a000-000000000005";
const installation = "00000000-0000-4000-a000-000000000006";
const replacement = "00000000-0000-4000-a000-000000000007";
const position = "00000000-0000-4000-a000-000000000008";
const orphan = "00000000-0000-4000-a000-000000000009";
const siteNode = { id: site, name: "试验厂区", nodeType: "SITE", path: "/" + site + "/" };
const unitNode = { id: unit, parentId: site, name: "主装置一", nodeType: "UNIT", path: siteNode.path + unit + "/" };
const classNode = { id: pump, name: "泵", level: 1, path: "/" + pump + "/" };
const menus = [{ code: "equipment", name: "设备台账", routePath: ledger, children: [] }];
const user = {
  username: "ledger",
  permissions: ["asset:equipment:view", "asset:location:view", "asset:class:view"],
  menus,
} as CurrentUser;
let app: VueWrapper | undefined;
let pinia: Pinia;
let cache: QueryClient;
let urls: URL[];
let revoked: boolean;
function json(body: unknown, status = 200) {
  return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
}
function render() {
  app?.unmount();
  app = mount(AssetListView, {
    props: { kind: "equipment" },
    global: { plugins: [pinia, router, ElementPlus, [VueQueryPlugin, { queryClient: cache }]] },
  });
  return app;
}
function lastLedger() {
  return urls.filter((url) => url.pathname.endsWith("/equipments/ledger")).at(-1)?.searchParams;
}

beforeEach(async () => {
  urls = [];
  revoked = false;
  cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  pinia = createPinia();
  setActivePinia(pinia);
  useAuthStore().setUser(user);
  registerMenuRoutes(menus);
  await router.push("/");
  await router.push(ledger);
  vi.stubGlobal("fetch", vi.fn(async (request: Request) => {
    const url = new URL(request.url);
    urls.push(url);
    const path = url.pathname.replace(/^\/api\/v1\/asset\//, "");
    const query = url.searchParams;
    if (request.method !== "GET") throw new Error("台账只能查询");
    if (path === "locations/tree") return json(query.get("parentId") === site ? [unitNode] : [siteNode]);
    if (path === "classes/tree") return json([classNode]);
    if (path === "locations/" + unit) return revoked ? json({}, 404) : json(unitNode);
    if (path === "classes/" + pump) return json(classNode);
    if (path === "equipments/ledger") {
      if (query.has("locationId") && revoked) return json({ detail: "隐藏的设备资料" }, 404);
      const current = {
        id: newPump, locationId: position, equipCode: "EQ0000002", name: "循环泵", tagNo: "P-101",
        useStatus: "RUNNING", techStatus: "GOOD",
      };
      // 故意给旧安装传入实物的现时状态，列表也不能当作旧快照。
      const items = query.get("history") === "true" ? [
        { ...current, id: oldPump, equipCode: "EQ0000001", installationId: installation,
          installedAt: "2026-09-01T00:00:00Z", removedAt: "2026-09-30T16:00:00Z", techStatus: "BAD" },
        { ...current, installationId: replacement, installedAt: "2026-09-30T16:00:00Z" },
        { ...current, id: oldPump, equipCode: "EQ0000001", installationId: orphan,
          installedAt: "2026-08-01T00:00:00Z", useStatus: null, techStatus: null },
      ] : [current];
      return json({ page: Number(query.get("page")), size: 20, total: 22, items });
    }
    throw new Error("未登记请求：" + path);
  }));
});

afterEach(() => {
  app?.unmount();
  app = undefined;
  cache.clear();
  registerMenuRoutes([]);
  vi.unstubAllGlobals();
});

describe("WP-2.8 W02 设备台账", () => {
  it("位置和分类逐级查，按安装区间打开原实物；返回保留选中节点、查询、输入稿及页码", async () => {
    const list = render();
    await vi.waitFor(() => expect(list.text()).toContain("试验厂区"));
    expect(urls.some((url) => url.searchParams.has("parentId"))).toBe(false);
    await list.get('[aria-label="展开 试验厂区"]').trigger("click");
    await vi.waitFor(() => expect(list.text()).toContain("主装置一"));
    await list.get('[data-node="' + unit + '"]').trigger("click");
    await vi.waitFor(() => expect(lastLedger()?.get("locationId")).toBe(unit));
    await list.get('[data-node="' + pump + '"]').trigger("click");
    await vi.waitFor(() => expect(lastLedger()?.get("classId")).toBe(pump));
    await list.get("form input").setValue("P-101");
    await list.get("form").trigger("submit");
    await vi.waitFor(() => expect(lastLedger()?.get("q")).toBe("P-101"));
    await list.get('input[type="checkbox"]').setValue(true);
    await vi.waitFor(() => expect(list.text()).toContain("EQ0000001"));
    await list.get("form input").setValue("待提交");
    await list.get('[aria-label="下一页"]').trigger("click");
    await vi.waitFor(() => expect(lastLedger()?.get("page")).toBe("2"));
    await vi.waitFor(() => expect(list.findAll("tbody tr")).toHaveLength(3));
    const old = list.get("tbody tr");
    expect(old.text()).toContain("2026-10-01 00:00");
    expect(old.text()).toContain("已拆");
    expect(old.text()).not.toContain("不完好");
    expect(old.text()).not.toContain("运行");
    expect(list.text()).toContain("运行");
    expect(list.findAll("tbody tr")[1]?.text()).toContain("当前在位");
    expect(list.findAll("tbody tr")[2]?.text()).toContain("未登记拆下");
    expect(list.findAll("tbody tr")[2]?.text()).not.toContain("当前在位");
    expect(router.currentRoute.value.fullPath).not.toContain("P-101");
    const before = urls.length;
    await old.get("a").trigger("click");
    await vi.waitFor(() => expect(router.currentRoute.value.path).toBe(ledger + "/" + oldPump));
    expect(router.currentRoute.value.query).toEqual({ installationId: installation });
    list.unmount();
    app = mount(AssetBack, { props: { kind: "equipment" }, global: { plugins: [router] } });
    await app.get("[data-return]").trigger("click");
    await vi.waitFor(() => expect(router.currentRoute.value.path).toBe(ledger));
    const restored = render();
    await vi.waitFor(() => expect(restored.text()).toContain("EQ0000001"));
    expect(urls.slice(before).some((url) => url.pathname.endsWith("/equipments/ledger"))).toBe(true);
    expect(Object.fromEntries(lastLedger()!)).toEqual({
      locationId: unit, classId: pump, history: "true", q: "P-101", page: "2", size: "20",
    });
    expect((restored.get("form input").element as HTMLInputElement).value).toBe("待提交");
    await vi.waitFor(() => expect(restored.get('[data-node="' + unit + '"]').attributes("aria-pressed")).toBe("true"));
    await restored.get("form").trigger("submit");
    await vi.waitFor(() => expect(lastLedger()?.get("q")).toBe("待提交"));
    expect(lastLedger()?.get("page")).toBe("1");
  });

  it("只有设备查看权时保留实物检索，不查位置、分类或历史；越权链接不退回全范围", async () => {
    useAuthStore().setUser({ ...user, permissions: ["asset:equipment:view"] });
    const list = render();
    await vi.waitFor(() => expect(list.text()).toContain("EQ0000002"));
    expect(list.text()).not.toContain("按历史安装展开");
    expect(urls.map((url) => url.pathname)).toEqual(["/api/v1/asset/equipments/ledger"]);
    await router.replace(ledger + "?locationId=" + unit);
    await flushPromises();
    expect(list.text()).not.toContain("EQ0000002");
    expect(list.text()).toContain("权限");
    expect(urls).toHaveLength(1);
  });

  it("从档案按位置查看现装后，无权重读时收回旧行，不显示返回的隐藏资料", async () => {
    await router.replace(ledger + "?locationId=" + unit);
    const list = render();
    await vi.waitFor(() => expect(list.text()).toContain("EQ0000002"));
    expect(lastLedger()?.get("locationId")).toBe(unit);
    expect(lastLedger()?.get("history")).not.toBe("true");
    revoked = true;
    await cache.invalidateQueries({ queryKey: ["asset"] });
    await vi.waitFor(() => expect(list.text()).toContain("不存在"));
    expect(list.text()).not.toContain("EQ0000002");
    expect(list.text()).not.toContain("隐藏的设备资料");
  });
});
