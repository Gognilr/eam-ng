import { flushPromises, mount } from "@vue/test-utils";
import { afterEach, expect, it, vi } from "vitest";
import Panel from "@/modules/ops/components/SyncReviewPanel.vue";

const api = vi.hoisted(() => ({ GET: vi.fn(), POST: vi.fn() }));
vi.mock("@/api/client", () => ({ client: api, unwrap: async (r: unknown) => r, requireOk: async () => {} }));
afterEach(() => vi.resetAllMocks());
it("只按服务端动作办理，缺证据不提交，复核后回读", async () => {
  api.GET.mockResolvedValueOnce([
    { id: "a", opId: "op1", version: 1, proposed: "APPLIED", evidence: "依据甲", availableActions: ["confirm"] },
    { id: "b", opId: "op2", version: 0, availableActions: [] },
  ]).mockResolvedValueOnce([]);
  const wrapper = mount(Panel);
  await flushPromises();
  expect(wrapper.findAll("form")).toHaveLength(1);
  expect(wrapper.text()).toContain("依据甲");
  await wrapper.get("form").trigger("submit");
  expect(api.POST).not.toHaveBeenCalled();
  await wrapper.get("textarea").setValue("证".repeat(501));
  await wrapper.get("form").trigger("submit");
  expect(api.POST).not.toHaveBeenCalled();
  await wrapper.get("textarea").setValue("回查依据乙");
  await wrapper.get("form").trigger("submit");
  await flushPromises();
  expect(api.POST).toHaveBeenCalledWith("/api/v1/sync/reviews/{id}/actions/confirm", expect.objectContaining({
    params: { path: { id: "a" } }, body: { version: 1, decision: "APPLIED", evidence: "回查依据乙" },
  }));
  expect(wrapper.text()).not.toContain("依据甲");
});
it("提交受阻清空旧证据，禁止自动重发", async () => {
  api.GET.mockResolvedValueOnce([{ id: "a", version: 0, availableActions: ["propose"] }]).mockRejectedValue(new Error());
  api.POST.mockRejectedValue(new Error());
  const wrapper = mount(Panel);
  await flushPromises();
  await wrapper.get("select").setValue("RETRY");
  await wrapper.get("textarea").setValue("已核无副作用");
  await wrapper.get("form").trigger("submit");
  await flushPromises();
  expect(api.POST).toHaveBeenCalledTimes(1);
  expect(wrapper.find("form").exists()).toBe(false);
});
