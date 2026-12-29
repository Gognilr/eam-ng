import { mount, flushPromises } from "@vue/test-utils";
import { expect, test, vi } from "vitest";
import { reactive } from "vue";
import ForecastTrend from "../src/modules/pm/ForecastTrend.vue";
import SwitchPanel from "../src/modules/ops/components/SwitchPanel.vue";

const auth = reactive({ user: { id: "tester", permissions: ["sys:config:edit"] },
  can: (right: string): boolean => auth.user.permissions.includes(right) });
vi.mock("@/app/stores/auth", () => ({ useAuthStore: () => auth }));
const get = vi.fn();
const put = vi.fn();
const post = vi.fn();
vi.mock("@/api/client", () => ({ client: { POST: (...args: unknown[]) => post(...args), GET: (...args: unknown[]) => get(...args), PUT: (...args: unknown[]) => put(...args) },
  unwrap: async (result: unknown) => result }));

test("AC-PM-014 外推区间使用虚线，历史实测点独立显示", () => {
  const view = mount(ForecastTrend, { props: { evidence: {
    evaluated: "2026-07-01T00:00:00Z",
    trace: { key: { unit: "℃" }, samples: [
      { at: "2026-06-28T00:00:00Z", value: 57 },
      { at: "2026-07-01T00:00:00Z", value: 60 },
    ] },
    estimate: { fitted: 60, limit: 80, crossing: "2026-07-21T00:00:00Z" },
  } } });
  expect(view.findAll("circle")).toHaveLength(2);
  expect(view.find("line.projection").attributes("stroke-dasharray")).toBeTruthy();
  expect(view.text()).toContain("80");
});

test("关闭后读取服务端版本，撤权后撤下入口，不提供知识问答开关", async () => {
  const flag = { name: "状态预测", code: "pm.condition-forecast", enabled: true, version: 3, availableActions: ["disable"] };
  get.mockResolvedValueOnce([flag]).mockResolvedValueOnce([{ ...flag, enabled: false, version: 4, availableActions: [] }]);
  put.mockResolvedValueOnce({ ...flag, enabled: false, version: 4 });
  const wrapper = mount(SwitchPanel);
  await flushPromises();
  expect(wrapper.text()).toContain("知识问答");
  expect(wrapper.findAll("[data-switch]")).toHaveLength(1);
  await wrapper.get("[data-switch]").trigger("click");
  await wrapper.get("form").trigger("submit");
  await flushPromises();
  expect(put).toHaveBeenCalledWith("/api/v1/config/feature-flags/{code}",
    expect.objectContaining({ body: { enabled: false, version: 3 } }));
  expect(get).toHaveBeenCalledTimes(2);
  expect(wrapper.text()).toContain("已关闭");
  auth.user.permissions = [];
  await flushPromises();
  expect(wrapper.find("[data-switch]").exists()).toBe(false);
  expect(wrapper.text()).not.toContain("状态预测");
  wrapper.unmount();
});

test("变更响应成功但再次读取版本不一致时不得显示已确认成功", async () => {
  auth.user.permissions = ["sys:config:edit"];
  get.mockReset();
  put.mockReset();
  const flag = { code: "inspection.missed-penalty", name: "漏检扣分", enabled: false, version: 5, availableActions: ["enable"] };
  get.mockResolvedValueOnce([flag]).mockResolvedValueOnce([{ ...flag, version: 7 }]);
  put.mockResolvedValueOnce({ ...flag, enabled: true, version: 6 });
  const wrapper = mount(SwitchPanel);
  await flushPromises();
  await wrapper.get("[data-switch]").trigger("click");
  await wrapper.get("form").trigger("submit");
  await flushPromises();
  expect(wrapper.text()).toContain("变更后状态或版本未能核实");
  expect(wrapper.text()).not.toContain("已回读版本");
  wrapper.unmount();
});

test("AC-FEATURE-001 原版风险排查停用，缺核准的许可和缺映射的上报不能借用入口", async () => {
  auth.user.permissions = ["ops:module:toggle"];
  get.mockReset();
  post.mockReset();
  const risk = { name: "风险排查", code: "hazard.risk", version: 3, enabled: true, availableActions: ["disable"] };
  const others = [
    { name: "积分", code: "hazard.act", version: 2, enabled: true, availableActions: ["disable"] },
    { name: "许可", code: "permit", version: 1, enabled: false, blocked: "未批准", availableActions: [] },
    { name: "上报", code: "submission", version: 1, enabled: false, blocked: "缺映射", availableActions: [] },
  ];
  get.mockResolvedValueOnce([risk, ...others])
    .mockResolvedValueOnce([{ ...risk, version: 4, enabled: false, availableActions: ["enable"] }, ...others]);
  const wrapper = mount(SwitchPanel);
  await flushPromises();
  expect(wrapper.findAll("[data-switch]")).toHaveLength(2);
  expect(wrapper.text()).toContain("未批准");
  expect(wrapper.text()).toContain("缺映射");
  await wrapper.get('[data-switch="hazard.risk"]').trigger("click");
  await wrapper.get("form input").setValue("检修期");
  await wrapper.get("form").trigger("submit");
  await flushPromises();
  expect(post).toHaveBeenCalledTimes(1);
  expect(post).toHaveBeenCalledWith("/api/v1/feature/modules/{code}/actions/disable", {
    params: { path: { code: "hazard.risk" } }, body: { reason: "检修期", version: 3 },
  });
  expect(wrapper.text()).toContain("风险排查已关闭，已回读版本 4");
  expect(wrapper.get('[data-switch="hazard.act"]').text()).toBe("关闭");
  wrapper.unmount();
});
