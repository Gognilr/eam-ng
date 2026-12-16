import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import { createPinia, setActivePinia, type Pinia } from "pinia";
import ElementPlus from "element-plus";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { CurrentUser } from "@/api/auth";
import { useAuthStore } from "@/app/stores/auth";
import LedgerTree from "@/modules/asset/components/LedgerTree.vue";

const id = (n: number) => "00000000-0000-4000-a000-" + String(n).padStart(12, "0");
const first = id(1), other = id(2), owner = id(3), previous = id(4);
const locations = "/api/v1/asset/locations/";
const units = "/api/v1/org/units/";
const launch = "[data-location-ownership]";
const user = {
  username: "test",
  permissions: ["asset:equipment:view", "asset:location:view"],
  menus: [{ code: "equipment", name: "设备台账", routePath: "/asset/equipments", children: [] }],
} as CurrentUser;
const nodes = [
  { id: first, nodeType: "UNIT", name: "试验装置", version: 3, effectiveOwnerOrgId: owner },
  { id: other, nodeType: "UNIT", name: "另一装置", version: 2, ownerOrgId: owner, effectiveOwnerOrgId: owner },
  { id: id(5), nodeType: "SITE", name: "试验厂区", version: 1 },
];
const item = {
  id: id(10), locationId: first, oldOwnerOrgId: previous, newOwnerOrgId: owner,
  changedAt: "2026-10-08T01:13:00Z", affectedCount: 0, reason: "调整管辖范围",
};
function json(value: unknown, status = 200) {
  return new Response(JSON.stringify(value), { status, headers: { "Content-Type": "application/json" } });
}

let pinia: Pinia;
let cache: QueryClient;
let tree: VueWrapper | undefined;
let requests: string[];
let history: (location: string, page: number, size: number) => Response | Promise<Response>;
beforeEach(() => {
  pinia = createPinia();
  setActivePinia(pinia);
  useAuthStore().setUser(user);
  cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  requests = [];
  history = (locationId, page, size) => json({ page, size, total: 1, items: [{ ...item, locationId }] });
  vi.stubGlobal("fetch", vi.fn(async (request: Request) => {
    const { pathname, searchParams } = new URL(request.url);
    requests.push(request.method + " " + pathname);
    if (request.method !== "GET") throw new Error("属地核对只读");
    if (pathname === locations + "tree") return json(nodes);
    if (pathname === locations + first) return json(nodes[0]);
    if (pathname === locations + other) return json(nodes[1]);
    if (pathname === locations + id(5)) return json(nodes[2]);
    if (pathname.endsWith("/owner-history")) {
      return history(pathname.split("/").at(-2)!, Number(searchParams.get("page")), Number(searchParams.get("size")));
    }
    if (pathname === units + owner) return json({ id: owner, name: "现行一车间", remark: "无关资料" });
    if (pathname === units + previous) return json({ detail: "不可见的旧单位" }, 404);
    throw new Error("未登记查询：" + pathname);
  }));
});

afterEach(() => {
  tree?.unmount();
  cache.clear();
  vi.unstubAllGlobals();
});

async function select(selected = first) {
  const view = mount(LedgerTree, {
    props: { kind: "location", selected },
    global: { plugins: [pinia, ElementPlus, [VueQueryPlugin, { queryClient: cache }]] },
  });
  tree = view;
  await vi.waitFor(() => expect(view.find(launch).exists()).toBe(true));
  expect(requests.some((url) => url.endsWith("/owner-history") || url.includes(units))).toBe(false);
  await view.get(launch).trigger("click");
  return view;
}

function readUnits() {
  useAuthStore().setUser({ ...user, permissions: [...(user.permissions ?? []), "sys:org:view"] });
}

describe("AC-ASSET-001 · 位置树只读核对属地，不推断历史单据或祖先的属地", () => {
  it("按需分页，区分继承与本级设置；只查本页实际单位，目录不可见时仍保留变更", async () => {
    readUnits();
    history = (_, page, size) => json({
      page, size, total: size + 1,
      items: page === 1 ? Array.from({ length: size }, (_, i) => ({
        ...item, id: id(10 + i), newOwnerOrgId: i ? owner : undefined,
      })) : [{ ...item, id: id(50), reason: "更早的调整" }],
    });
    const view = await select();
    await vi.waitFor(() => expect(view.text()).toContain("现行一车间"));
    expect(view.text()).toContain("继承上级");
    expect(view.text()).toContain("按上级继承");
    expect(view.text()).toContain("2026-10-08 09:13");
    expect(view.text()).toContain("影响下级 0 个");
    expect(view.text()).toContain("调整管辖范围");
    expect(view.text()).toContain("当前目录");
    expect(view.text()).not.toContain("不可见的旧单位");
    expect(view.text()).not.toContain("无关资料");
    expect(requests.filter((url) => url.includes("/org/")).sort()).toEqual(["GET " + units + owner, "GET " + units + previous]);
    await view.get('[aria-label="下一页"]').trigger("click");
    await vi.waitFor(() => expect(view.text()).toContain("更早的调整"));
    expect(view.text()).not.toContain("调整管辖范围");
    expect(view.emitted("select")).toBeUndefined();
  });

  it("无组织目录权限时只说明指定关系，不展示内部编号或误报无属地；没有写入口", async () => {
    const view = await select(other);
    await vi.waitFor(() => expect(view.text()).toContain("调整管辖范围"));
    expect(view.text()).toContain("本级指定");
    expect(view.text()).toContain("已指定");
    expect(view.text()).not.toContain("未设置");
    expect(view.text()).not.toContain(owner);
    expect(view.text()).not.toContain(previous);
    expect(requests.every((url) => url.startsWith("GET " + locations))).toBe(true);
    useAuthStore().setUser({ ...user, permissions: ["asset:equipment:view"] });
    await flushPromises();
    expect(view.find(launch).exists()).toBe(false);
    expect(view.text()).not.toContain("调整管辖范围");
  });

  it("无生效单位与继承不同；移动位置前后均未直接指定，仍保留这条历史", async () => {
    readUnits();
    history = (locationId, page, size) => json({
      page, size, total: 1, items: [{ ...item, locationId, oldOwnerOrgId: null, newOwnerOrgId: null, reason: "调整上级位置" }],
    });
    const view = await select(id(5));
    await vi.waitFor(() => expect(view.text()).toContain("调整上级位置"));
    expect(view.text()).toContain("暂无生效属地");
    expect(view.text().match(/按上级继承/g)).toHaveLength(2);
    expect(view.text()).not.toContain("改为继承");
    expect(requests.some((url) => url.includes("/org/"))).toBe(false);
  });

  it("快速切换后旧位置的迟到响应不能进入新窗口或引发组织查询", async () => {
    readUnits();
    let finish!: () => void;
    history = (location, page, size) => location === first
      ? new Promise<Response>((resolve) => { finish = () => resolve(json({ page, size, total: 1, items: [item] })); })
      : json({ page, size, total: 0, items: [] });
    const view = await select();
    await vi.waitFor(() => expect(finish).toBeTypeOf("function"));
    await view.setProps({ selected: other });
    await vi.waitFor(() => expect(view.find(launch).exists()).toBe(true));
    await view.get(launch).trigger("click");
    await vi.waitFor(() => expect(view.text()).toContain("暂无本级属地变更记录"));
    finish();
    await flushPromises();
    expect(view.text()).not.toContain("调整管辖范围");
    expect(view.text()).toContain("本级指定");
    expect(requests.some((url) => url.endsWith(previous))).toBe(false);
  });

  it("异位置回执行拒绝展示；重新读取后若服务器撤权，隐藏旧资料和错误详情", async () => {
    readUnits();
    history = (_, page, size) => json({ page, size, total: 1, items: [{ ...item, locationId: other }] });
    const view = await select();
    await vi.waitFor(() => expect(view.text()).toContain("无法核对属地变更"));
    expect(view.text()).not.toContain("调整管辖范围");
    expect(requests.some((url) => url.includes(units))).toBe(false);
    history = (_, page, size) => json({ page, size, total: 1, items: [item] });
    await view.get('[role="alert"] button').trigger("click");
    await vi.waitFor(() => expect(view.text()).toContain("调整管辖范围"));
    history = () => json({ detail: "不应显示的错误原文" }, 404);
    await cache.invalidateQueries({ queryKey: ["asset", "location-ownership"] });
    await vi.waitFor(() => expect(view.text()).toContain("不在可查看的范围"));
    expect(view.text()).not.toContain("调整管辖范围");
    expect(view.text()).not.toContain("不应显示的错误原文");
    expect(view.text()).not.toContain("现行一车间");
  });
});
