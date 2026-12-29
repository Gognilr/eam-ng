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
vi.mock("@/api/client", () => ({ client: { GET: (...args: unknown[]) => get(...args), PUT: (...args: unknown[]) => put(...args) },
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
