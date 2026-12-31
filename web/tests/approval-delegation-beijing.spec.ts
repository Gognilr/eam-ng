import { mount } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia } from "pinia";
import ElementPlus, { ElDatePicker } from "element-plus";
import { expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import TodoListView from "@/modules/approval/views/TodoListView.vue";

it("QA-05 委托按北京时间输入及回填，不因浏览器 +09 时区提前一小时，未改字段保留原瞬间", async ({ onTestFinished }) => {
  vi.stubEnv("TZ", "Asia/Tokyo");
  onTestFinished(() => {
    vi.unstubAllEnvs();
  });

  const old = {
    id: "00000000-0000-4000-8000-000000001001",
    toUserId: "00000000-0000-4000-8000-000000001002",
    startAt: "2027-04-02T09:00:30.123456+09:00", endAt: "2027-04-03T09:00:40.654321+09:00",
    docTypes: ["EQUIP_CHANGE"], reason: "原委托原因", status: "ACTIVE", version: 3,
  };
  expect(new Date("2027-04-02T09:00:00").getTimezoneOffset()).toBe(-540);
  const writes: Array<{ verb: string; body: Record<string, unknown> }> = [];
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/approval/todo", name: "approval-todo", component: TodoListView }] });
  await router.push("/approval/todo");
  const cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  vi.stubGlobal("fetch", vi.fn(async (req: Request) => {
    const { pathname } = new URL(req.url);
    if (pathname === "/api/v1/approval/todo") return Response.json({ items: [], total: 0 });
    if (req.method === "GET") {
      expect(pathname).toBe("/api/v1/approval/delegations");
      return Response.json([old]);
    }
    expect(pathname).toBe("/api/v1/approval/delegations" + (req.method === "PUT" ? "/" + old.id : ""));
    writes.push({ verb: req.method, body: await req.json() });
    return Response.json(old, { status: req.method === "POST" ? 201 : 200 });
  }));
  const view = mount(TodoListView, { global: { plugins: [router, createPinia(), ElementPlus, [VueQueryPlugin, { queryClient: cache }]] } });
  const named = (label: string) => view.findAll("button").find((button) => button.text() === label);
  try {
    await view.get("#tab-delegations").trigger("click");
    await vi.waitFor(() => expect(named("设置委托")).toBeDefined());
    await named("设置委托")!.trigger("click");
    await view.get('input[placeholder="UUID"]').setValue(old.toUserId);
    await view.get("textarea").setValue("合成跨日委托");
    const pickers = view.findAllComponents(ElDatePicker);
    expect(pickers.length).toBe(2);
    const walls = ["2027-04-02 09:00:00", "2027-04-03 01:00:00"];
    // DatePicker 默认型回传浏览器本地 Date；明确 value-format 后回传表单的民用时钟文本。
    pickers.forEach((picker, index) => picker.vm.$emit("update:modelValue",
      picker.props("valueFormat") ? walls[index] : new Date(walls[index]!.replace(" ", "T"))));
    await named("保存")!.trigger("click");
    await vi.waitFor(() => expect(writes).toHaveLength(1));
    expect(writes[0]).toMatchObject({ verb: "POST", body: { startAt: "2027-04-02T09:00:00+08:00",
      endAt: "2027-04-03T01:00:00+08:00", reason: "合成跨日委托" } });

    await vi.waitFor(() => expect(named("修改")).toBeDefined());
    await named("修改")!.trigger("click");
    expect(view.text()).toContain("开始时间（北京时间）");
    expect(view.findAllComponents(ElDatePicker).map((picker) => picker.props("modelValue")))
      .toEqual(["2027-04-02 08:00:30", "2027-04-03 08:00:40"]);
    await view.get("textarea").setValue("仅修改原因");
    await named("保存")!.trigger("click");
    await vi.waitFor(() => expect(writes).toHaveLength(2));
    expect(writes[1]).toMatchObject({ verb: "PUT", body: { version: 3, startAt: old.startAt, endAt: old.endAt,
      cancelled: false, reason: "仅修改原因" } });
  } finally {
    view.unmount();
    cache.clear();
    vi.unstubAllGlobals();
  }
});
