import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { flushPromises, mount } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia, setActivePinia } from "pinia";
import type { Plugin } from "vue";
import CommandPalette from "@/components/CommandPalette/CommandPalette.vue";
import { searchDocuments } from "@/api/search";
import { registerMenuRoutes, router } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";
import type { components } from "@/api/generated/schema";

vi.mock("@/api/search", () => ({ searchDocuments: vi.fn() }));

type Menu = NonNullable<components["schemas"]["CurrentUser"]["menus"]>[number];
const menus = [
  {
    code: "approval:todo:list",
    parentCode: null,
    name: "我的待办",
    routePath: "/approval/todo",
    children: [],
  },
  {
    code: "demo:request:list",
    parentCode: null,
    name: "示例单据",
    routePath: "/demo/requests",
    children: [],
  },
] as unknown as Menu[];

function testPlugins(): Array<Plugin | [Plugin, ...unknown[]]> {
  const pinia = createPinia();
  setActivePinia(pinia);
  useAuthStore(pinia).setUser({ username: "scenario-user", menus } as components["schemas"]["CurrentUser"]);
  return [pinia, [VueQueryPlugin, { queryClient: new QueryClient() }], router];
}

describe("AC-SRCH-002 global command panel", () => {
  beforeEach(() => {
    registerMenuRoutes(menus);
    vi.mocked(searchDocuments).mockResolvedValue({
      items: [
        {
          group: "DOCUMENT",
          docType: "DEMO_REQ",
          docId: "document-id",
          title: "机械密封规程",
          snippet: "检修步骤",
          highlightedSnippet: "机械密封",
          detailRoute: "/demo/requests",
          sourceUpdatedAt: "2026-10-01T09:00:00Z",
        },
      ],
      total: 1,
      page: 0,
      size: 20,
    } as Awaited<ReturnType<typeof searchDocuments>>);
  });

  afterEach(() => {
    registerMenuRoutes([]);
    vi.clearAllMocks();
    vi.restoreAllMocks();
  });

  it("opens with Ctrl+K, displays server groups, and opens the selected registered result", async () => {
    const push = vi.spyOn(router, "push").mockResolvedValue(undefined);
    const wrapper = mount(CommandPalette, {
      props: { modelValue: false, menus },
      global: { plugins: [...testPlugins()] },
    });

    document.dispatchEvent(new KeyboardEvent("keydown", { key: "k", ctrlKey: true, bubbles: true }));
    await flushPromises();
    expect(wrapper.find('[role="dialog"]').exists()).toBe(true);

    const input = wrapper.get('input[aria-label="全局搜索"]');
    await input.setValue("机械密封");
    await flushPromises();

    expect(wrapper.text()).toContain("规程与文档");
    expect(wrapper.text()).toContain("机械密封规程");
    expect(searchDocuments).toHaveBeenCalledWith("机械密封", [], 0);
    document.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true }));
    await flushPromises();
    expect(push).toHaveBeenCalledWith("/demo/requests");

    wrapper.unmount();
  });

  it("offers only current-user menu navigation and refuses an external result route", async () => {
    vi.mocked(searchDocuments).mockResolvedValue({
      items: [
        {
          group: "DOCUMENT",
          docType: "DEMO_REQ",
          docId: "external",
          title: "外部路由",
          snippet: "",
          highlightedSnippet: "",
          detailRoute: "//invalid.example/path",
          sourceUpdatedAt: "2026-10-01T09:00:00Z",
        },
      ],
      total: 1,
      page: 0,
      size: 20,
    } as Awaited<ReturnType<typeof searchDocuments>>);
    const wrapper = mount(CommandPalette, {
      props: { modelValue: true, menus },
      global: { plugins: [...testPlugins()] },
    });
    await wrapper.get('input[aria-label="全局搜索"]').setValue("外部");
    await flushPromises();

    expect(wrapper.text()).toContain("操作");
    expect(wrapper.text()).toContain("我的待办");
    expect(wrapper.findAll("a").some((link) => link.attributes("href")?.startsWith("//"))).toBe(
      false,
    );
    expect(wrapper.text()).toContain("外部路由");

    wrapper.unmount();
  });

  it("skips mismatched equipment links, preserves the code and ignores IME confirmation", async () => {
    const id = "00000000-0000-4000-8000-000000000123";
    const path = "/asset/equipments/" + id;
    const allowed = [...menus, { code: "asset:equipment:list", name: "设备台账", routePath: "/asset/equipments", children: [] }];
    const plugins = testPlugins();
    useAuthStore().setUser({ username: "qa", menus: allowed } as components["schemas"]["CurrentUser"]);
    registerMenuRoutes(allowed);
    vi.mocked(searchDocuments).mockResolvedValue({
      items: [
        { group: "EQUIPMENT", docType: "EQUIPMENT", docId: "mismatch", title: "不匹配", detailRoute: path },
        { group: "EQUIPMENT", docType: "EQUIPMENT", docId: id, title: "P-A 循环泵",
          snippet: "EQ-A P-A 循环泵", detailRoute: path },
      ],
      total: 2, page: 0, size: 20,
    });
    const push = vi.spyOn(router, "push").mockResolvedValue(undefined);
    const wrapper = mount(CommandPalette, {
      props: { modelValue: true, menus: allowed },
      global: { plugins },
    });
    await wrapper.get("input").setValue("EQ-A");
    await flushPromises();
    expect(wrapper.get(".palette-item").attributes("disabled")).toBeDefined();
    expect(wrapper.get(".palette-item.selected").text()).toContain("EQ-A");
    document.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", isComposing: true, bubbles: true }));
    expect(push).not.toHaveBeenCalled();
    document.dispatchEvent(new KeyboardEvent("keydown", { key: "Enter", bubbles: true }));
    await flushPromises();
    expect(push).toHaveBeenCalledWith(path);
    wrapper.unmount();
  });
});
