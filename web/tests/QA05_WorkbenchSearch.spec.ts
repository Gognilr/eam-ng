import { mount, type VueWrapper } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia } from "pinia";
import ElementPlus from "element-plus";
import { afterEach, describe, expect, it, vi } from "vitest";
import type { Component } from "vue";
import { createMemoryHistory, createRouter } from "vue-router";
import SearchView from "@/modules/search/views/SearchView.vue";
import WorkbenchView from "@/modules/workbench/WorkbenchView.vue";

const messagePageSize = 10;
const allMessages = Array.from({ length: 23 }, (_, index) => ({
  id: String(index + 1),
  title: "合成消息 " + (index + 1),
  body: "仅用于基础页面回归",
}));
const messageSelector = '[aria-label="当前用户站内消息"] strong';
const nextPage = '[aria-label="下一页"]';
const previousPage = '[aria-label="上一页"]';
const emptyText = "当前没有平台待办";
const lifecycleItem = { docId: "qa-life-1", docType: "DEMO_REQ", title: "生命周期样例", dueAt: null };
const approvalItem = { id: "qa-apv-1", docId: "qa-apv-doc", docType: "DEMO_REQ", docTitle: "审批样例", dueAt: null };

let wrapper: VueWrapper | undefined;
let cache: QueryClient | undefined;

afterEach(() => {
  wrapper?.unmount();
  wrapper = undefined;
  cache?.clear();
  cache = undefined;
  vi.unstubAllGlobals();
});

function fixture() {
  const state = { failApproval: false, failLifecycle: false, lifecycleItems: [] as typeof lifecycleItem[],
    approvalItems: [] as typeof approvalItem[] };
  const requests: { path: string; query: URLSearchParams }[] = [];
  vi.stubGlobal("fetch", vi.fn(async (request: Request) => {
    const { pathname: path, searchParams: query } = new URL(request.url);
    requests.push({ path, query });
    function json(body: unknown, status = 200) {
      return new Response(JSON.stringify(body), { status, headers: { "Content-Type": "application/json" } });
    }
    if (path === "/api/v1/approval/todo") {
      return state.failApproval ? json({ detail: "合成审批失败" }, 503) : json({ items: state.approvalItems });
    }
    if (path === "/api/v1/lifecycle/todos") {
      return state.failLifecycle ? json({ detail: "合成生命周期失败" }, 503) : json(state.lifecycleItems);
    }
    if (path === "/api/v1/notify/messages") {
      const page = Number(query.get("page")), size = Number(query.get("size"));
      return json({ items: allMessages.slice((page - 1) * size, page * size), page, size, total: allMessages.length });
    }
    if (path === "/api/v1/search") {
      const q = query.get("q"), page = Number(query.get("page"));
      return json({ items: [{ title: q + "/" + page, docId: "qa-" + page, docType: query.get("types") }],
        page, size: 20, total: 23 });
    }
    throw new Error("回归未登记接口：" + path);
  }));
  return { state, requests };
}

async function render(view: Component) {
  const router = createRouter({ history: createMemoryHistory(),
    routes: [{ path: "/", component: { render: () => null } }] });
  await router.push("/");
  cache = new QueryClient({ defaultOptions: { queries: { retry: false, staleTime: 10_000 } } });
  const result = mount(view, { global: { plugins: [createPinia(), router, ElementPlus, [VueQueryPlugin, { queryClient: cache }]] } });
  wrapper = result;
  return result;
}

describe("QA-05 平台工作台与检索", () => {
  it("W1：站内消息按 10/10/3 条翻页并可返回，仍使用固定页长", async () => {
    const { requests } = fixture();
    const page = await render(WorkbenchView);
    const read = () => page.findAll(messageSelector).map((row) => row.text());
    const check = async (n: number, from: number, until: number) => vi.waitFor(() => {
      expect(page.text()).toContain(n + " / 3 · 共 23 项");
      expect(read()).toEqual(allMessages.slice(from, until).map((m) => m.title));
    });
    await check(1, 0, 10);
    await page.get(nextPage).trigger("click");
    await check(2, 10, 20);
    await page.get(nextPage).trigger("click");
    await check(3, 20, 23);
    await page.get(previousPage).trigger("click");
    await check(2, 10, 20);
    await page.get(previousPage).trigger("click");
    await check(1, 0, 10);
    const pages = requests.filter(({ path }) => path === "/api/v1/notify/messages");
    expect(new Set(pages.map(({ query }) => query.get("page")))).toEqual(new Set(["1", "2", "3"]));
    expect(pages.every(({ query }) => query.get("size") === String(messagePageSize))).toBe(true);
  });

  it.each([[true, false], [false, true], [true, true]])(
    "W2：源失败时不误报无待办，逐源恢复 (%s, %s)", async (failApproval, failLifecycle) => {
      const { state, requests } = fixture();
      state.failApproval = failApproval;
      state.failLifecycle = failLifecycle;
      const page = await render(WorkbenchView);
      const actions = async (label: string) => {
        const retry = page.findAll("button").find((button) => button.text() === label);
        expect(retry, label).toBeDefined();
        await retry?.trigger("click");
      };
      await vi.waitFor(() => {
        if (failApproval) expect(page.text()).toContain("审批待办：合成审批失败");
        if (failLifecycle) expect(page.text()).toContain("生命周期待办：合成生命周期失败");
      });
      expect(page.text()).not.toContain(emptyText);
      if (failApproval) {
        state.failApproval = false;
        await actions("重试审批待办");
        await vi.waitFor(() => expect(page.text()).not.toContain("审批待办：合成审批失败"));
        if (failLifecycle) expect(page.text()).not.toContain(emptyText);
      }
      if (failLifecycle) { state.failLifecycle = false; await actions("重试生命周期待办"); }
      await vi.waitFor(() => expect(page.text()).toContain(emptyText));
      expect(requests.filter(({ path }) => path === "/api/v1/approval/todo")).toHaveLength(failApproval ? 2 : 1);
      expect(requests.filter(({ path }) => path === "/api/v1/lifecycle/todos")).toHaveLength(failLifecycle ? 2 : 1);
    },
  );

  it("W2：一个来源失败时保留另一个来源的成功数据", async () => {
    const { state } = fixture();
    state.failApproval = true;
    state.lifecycleItems = [lifecycleItem];
    const page = await render(WorkbenchView);
    await vi.waitFor(() => {
      expect(page.text()).toContain("审批待办：合成审批失败");
      expect(page.findAll('[aria-label="当前用户待办"] strong').map((row) => row.text())).toEqual(["生命周期样例"]);
    });
    expect(page.text()).not.toContain(emptyText);
    state.failApproval = false;
    state.approvalItems = [approvalItem];
    await page.findAll("button").find((button) => button.text() === "重试审批待办")?.trigger("click");
    await vi.waitFor(() => {
      const titles = page.findAll('[aria-label="当前用户待办"] strong').map((row) => row.text());
      expect(new Set(titles)).toEqual(new Set(["生命周期样例", "审批样例"]));
    });
  });

  it("W3：相关度固定的结果表不提供伪标题排序按钮", async () => {
    fixture();
    const page = await render(SearchView);
    expect(page.find('[aria-label="按标题排序"]').exists()).toBe(false);
    expect(page.get("thead th").text()).toBe("标题");
  });

  it("W4：未提交的检索词和类型不影响翻页，提交乙才回到首页", async () => {
    const { requests } = fixture();
    const page = await render(SearchView);
    const queryInput = page.get('[aria-label="检索词"]');
    const typesInput = page.get('[aria-label="单据类型"]');
    await queryInput.setValue("甲");
    await typesInput.setValue("ALPHA");
    await page.get("form").trigger("submit");
    await vi.waitFor(() => expect(page.get("tbody td").text()).toBe("甲/0"));
    await queryInput.setValue("乙");
    await typesInput.setValue("BETA");
    await page.get(nextPage).trigger("click");
    await vi.waitFor(() => expect(page.get("tbody td").text()).toBe("甲/1"));
    expect((queryInput.element as HTMLInputElement).value).toBe("乙");
    expect((typesInput.element as HTMLInputElement).value).toBe("BETA");
    await page.get("form").trigger("submit");
    await vi.waitFor(() => expect(page.get("tbody td").text()).toBe("乙/0"));
    expect(requests.filter(({ path }) => path === "/api/v1/search").map(({ query }) => Object.fromEntries(query))).toEqual([
      { q: "甲", types: "ALPHA", page: "0", size: "20" },
      { q: "甲", types: "ALPHA", page: "1", size: "20" },
      { q: "乙", types: "BETA", page: "0", size: "20" },
    ]);
  });
});
