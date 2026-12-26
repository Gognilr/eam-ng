import { flushPromises, mount } from "@vue/test-utils";
import { afterEach, expect, it, vi } from "vitest";
import Panel from "@/modules/approval/components/EquipmentReviewChanges.vue";
const get = vi.hoisted(() => vi.fn());
vi.mock("@/api/client", () => ({ client: { GET: get }, unwrap: async (result: unknown) => result }));
afterEach(() => vi.resetAllMocks());
it("按任务实例匹配主档差异，旧申请和其他实例不展示", async () => {
  get.mockResolvedValue([
    { id: "a", instanceId: "stale", changes: [{ changes: { serial_no: { after: "不可见" } } }] },
    { id: "a", instanceId: "i", changes: [{ version: 1, changes: { serial_no: { before: "旧出厂号", after: "新出厂号" } } }] },
  ]);
  const wrapper = mount(Panel, { props: { id: "a", instance: "i" } });
  await flushPromises();
  expect(wrapper.text()).toContain("旧出厂号");
  expect(wrapper.text()).toContain("新出厂号");
  expect(wrapper.text()).not.toContain("不可见");
  get.mockRejectedValue(new Error());
  await wrapper.setProps({ id: "b" });
  await flushPromises();
  expect(wrapper.text()).not.toContain("旧出厂号");
  expect(wrapper.text()).toContain("无法核对");
});
