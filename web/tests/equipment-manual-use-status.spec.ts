import { mount } from "@vue/test-utils";
import { createPinia } from "pinia";
import ElementPlus from "element-plus";
import { expect, it, vi } from "vitest";
import type { components } from "@/api/generated/schema";
import { useAuthStore } from "@/app/stores/auth";
import EquipmentManualUseStatus from "@/modules/asset/components/EquipmentManualUseStatus.vue";

it("Q-511：只提供服务端授权的五态范围，使用状态回执不能改变技术状况或自动重复提交", async () => {
  const id = "00000000-0000-4000-8000-000000000911";
  const base: components["schemas"]["EquipmentArchiveRef"] = {
    id, version: 2, equipCode: "SYNTH-PUMP", name: "合成设备", useStatus: "RUNNING", techStatus: "GOOD",
    availableActions: [{ code: "set-use-status", name: "调整使用状态" }],
  };
  const pinia = createPinia();
  useAuthStore(pinia).setUser({ id: "00000000-0000-4000-8000-000000000912",
    permissions: ["asset:equipment:status", "asset:equipment:view"] });
  const path = "/api/v1/asset/equipments/" + id;
  const posts: unknown[] = [];
  let reads = 0;
  const verified = { ...base, version: 4, useStatus: "STANDBY" };
  vi.stubGlobal("fetch", vi.fn(async (req: Request) => {
    const target = new URL(req.url).pathname;
    if (req.method === "GET") {
      expect(target).toBe(path);
      reads++;
      return Response.json(verified);
    }
    expect(req.method + " " + target).toBe("POST " + path + "/actions/set-use-status");
    posts.push(await req.json());
    return Response.json(posts.length === 1
      ? { ...verified, version: 3, techStatus: "BAD" } : verified);
  }));
  const view = mount(EquipmentManualUseStatus, {
    props: { equipment: base, historical: true },
    global: { plugins: [pinia, ElementPlus] },
  });
  const named = (label: string) => view.findAll("button").find((button) => button.text() === label);
  async function fillAndConfirm() {
    await named("调整使用状态")!.trigger("click");
    const selector = 'select[aria-label="新的使用状态"]';
    await vi.waitFor(() => expect(view.find(selector).exists()).toBe(true));
    const select = view.get(selector);
    expect(select.findAll("option").map((option) => option.attributes("value"))).toEqual([
      "", "RUNNING", "STANDBY", "UNDER_REPAIR", "OUTSOURCED", "IDLE",
    ]);
    const confirm = () => named("确认调整使用状态")!.element as HTMLButtonElement;
    await select.setValue("STANDBY");
    expect(confirm().disabled).toBe(true);
    await view.get('textarea[aria-label="调整原因"]').setValue("合成改备用依据");
    expect(confirm().disabled).toBe(false);
    await named("确认调整使用状态")!.trigger("click");
  }
  try {
    expect(named("调整使用状态")).toBeUndefined();
    await view.setProps({ historical: false });
    for (const useStatus of ["SEALED", "PENDING_SCRAP", "SCRAPPED"]) {
      await view.setProps({ equipment: { ...base, useStatus } });
      expect(named("调整使用状态")).toBeUndefined();
    }
    await view.setProps({ equipment: { ...base, availableActions: [{ code: "set-tech-status" }] } });
    expect(named("调整使用状态")).toBeUndefined();

    await view.setProps({ equipment: base });
    await fillAndConfirm();
    await vi.waitFor(() => expect(view.emitted("settled")).toHaveLength(1));
    expect(view.emitted("settled")?.[0]?.[0]).toMatchObject({ state: "unverified" });
    expect(posts).toEqual([{ version: 2, status: "STANDBY", reason: "合成改备用依据" }]);
    expect(reads).toBe(0);

    await view.setProps({ equipment: { ...base, version: 3 } });
    await fillAndConfirm();
    await vi.waitFor(() => expect(view.emitted("settled")).toHaveLength(2));
    expect(view.emitted("settled")?.[1]?.[0]).toMatchObject({ state: "verified", archive: verified });
    expect(posts).toEqual([{ version: 2, status: "STANDBY", reason: "合成改备用依据" },
      { version: 3, status: "STANDBY", reason: "合成改备用依据" }]);
    expect(reads).toBe(1);
  } finally {
    view.unmount();
    vi.unstubAllGlobals();
  }
});
