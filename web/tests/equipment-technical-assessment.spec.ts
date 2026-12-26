import { mount } from "@vue/test-utils";
import { createPinia } from "pinia";
import ElementPlus from "element-plus";
import { expect, it, vi } from "vitest";
import type { components } from "@/api/generated/schema";
import { useAuthStore } from "@/app/stores/auth";
import EquipmentTechnicalAssessment from "@/modules/asset/components/EquipmentTechnicalAssessment.vue";

it("Q-512：只有当前实物获发技术评定动作可明确提交；409 后不重放，可信读回不改变使用状态", async () => {
  const id = "00000000-0000-4000-8000-000000000801";
  const actor = "00000000-0000-4000-8000-000000000802";
  const base: components["schemas"]["EquipmentArchiveRef"] = {
    id, version: 4, name: "合成当前设备", equipCode: "TEST-PUMP", useStatus: "RUNNING", techStatus: "GOOD",
    availableActions: [{ code: "set-tech-status", name: "评定技术状况" }],
  };
  const pinia = createPinia();
  useAuthStore(pinia).setUser({ id: actor, permissions: ["asset:equipment:view", "asset:equipment:status"] });
  const attempts: unknown[] = [];
  const endpoint = "/api/v1/asset/equipments/" + id;
  let present = { ...base, version: 5 };
  vi.stubGlobal("fetch", vi.fn(async (req: Request) => {
    const path = new URL(req.url).pathname;
    if (req.method === "GET") {
      expect(path).toBe(endpoint);
      return Response.json(present);
    }
    expect(req.method + " " + path).toBe("POST " + endpoint + "/actions/set-tech-status");
    attempts.push(await req.json());
    if (attempts.length === 1) return Response.json({ title: "合成冲突" }, { status: 409 });
    present = { ...present, techStatus: "DEFECTIVE", version: 6 };
    return Response.json(present);
  }));
  const onSettled = vi.fn();
  const view = mount(EquipmentTechnicalAssessment, {
    props: { equipment: base, historical: true, onSettled },
    global: { plugins: [pinia, ElementPlus] },
  });
  const named = (label: string) => view.findAll("button").find((button) => button.text() === label);
  async function fillAndConfirm() {
    await named("评定技术状况")!.trigger("click");
    await vi.waitFor(() => expect(view.find('select[aria-label="新的技术状况"]').exists()).toBe(true));
    expect(named("确认提交评定")).toBeDefined();
    await view.get('select[aria-label="新的技术状况"]').setValue("DEFECTIVE");
    await view.get('textarea[aria-label="评定依据"]').setValue("合成现场评定");
    expect(attempts.length).toBeLessThan(2);
    await named("确认提交评定")!.trigger("click");
  }
  try {
    expect(named("评定技术状况")).toBeUndefined();
    await view.setProps({ historical: false, equipment: { ...base, useStatus: "SCRAPPED" } });
    expect(named("评定技术状况")).toBeUndefined();
    await view.setProps({ equipment: { ...base, availableActions: [] } });
    expect(named("评定技术状况")).toBeUndefined();
    expect(onSettled).not.toHaveBeenCalled();
    await view.setProps({ equipment: base });
    await fillAndConfirm();
    await vi.waitFor(() => expect(onSettled.mock.calls).toHaveLength(1));
    expect(onSettled.mock.calls[0]?.[0]).toMatchObject({
      state: "unverified", message: expect.stringContaining("档案版本或状态已变化"),
    });
    expect(attempts).toEqual([{ version: 4, status: "DEFECTIVE", reason: "合成现场评定" }]);
    await view.setProps({ equipment: present });
    await fillAndConfirm();
    await vi.waitFor(() => expect(onSettled.mock.calls).toHaveLength(2));
    expect(onSettled.mock.calls?.[1]?.[0]).toMatchObject({ state: "verified", archive: { id, version: 6,
      useStatus: "RUNNING", techStatus: "DEFECTIVE" } });
    expect(attempts).toEqual([{ version: 4, status: "DEFECTIVE", reason: "合成现场评定" },
      { version: 5, status: "DEFECTIVE", reason: "合成现场评定" }]);
  } finally {
    view.unmount();
    vi.unstubAllGlobals();
  }
});
