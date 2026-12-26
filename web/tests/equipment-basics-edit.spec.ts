import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import { createPinia, setActivePinia, type Pinia } from "pinia";
import ElementPlus, { ElDialog } from "element-plus";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { components } from "@/api/generated/schema";
import { useAuthStore } from "@/app/stores/auth";
import EquipmentBasicsEdit from "@/modules/asset/components/EquipmentBasicsEdit.vue";

type Archive = components["schemas"]["EquipmentArchiveRef"];
type Change = Pick<components["schemas"]["EquipmentUpdateRequest"], "version" | "name" | "remark">;
const uuid = (n: number) => "00000000-0000-4000-a000-" + String(n).padStart(12, "0");
const parent = uuid(1), other = uuid(2), actor = uuid(7);
const endpoint = (id: string) => "/api/v1/asset/equipments/" + id;
const archive: Archive = {
  id: parent, name: "原设备名称", remark: "保留原备注", equipCode: "EQ0000001", version: 8,
  availableActions: [{ code: "edit", label: "维护设备" }], locationId: uuid(4), attrVersionId: uuid(5),
  useStatus: "RUNNING", attrs: { field: "保留原参数" },
};
let current: Archive;
let wrapper: VueWrapper | undefined;
let pinia: Pinia;
let put: (body: Change) => Response | Promise<Response>;
let attempts: Change[];
let reads: string[];
let csrf: string | null;
const onVerified = vi.fn<(record: Archive) => void>();
const launch = "[data-equipment-basics-open]";
const review = "[data-equipment-basics-review]";
const confirm = "[data-equipment-basics-confirm]";
const nameInput = '[aria-label="设备名称"]';
const remarkInput = '[aria-label="设备备注"]';

function json(value: unknown, status = 200) {
  return new Response(JSON.stringify(value), { status, headers: { "Content-Type": "application/json" } });
}

beforeEach(() => {
  onVerified.mockClear();
  pinia = createPinia();
  setActivePinia(pinia);
  useAuthStore(pinia).setUser({ id: actor, username: "test", permissions: ["asset:equipment:view", "asset:equipment:edit"] });
  current = { ...archive };
  document.cookie = "XSRF-TOKEN=synthetic-test-token; Path=/";
  attempts = [];
  reads = [];
  csrf = null;
  put = (body) => {
    current = { ...current, ...body, remark: body.remark === null ? undefined : body.remark ?? current.remark, version: body.version + 1 };
    return json({ equipmentId: parent, version: current.version });
  };
  vi.stubGlobal("fetch", vi.fn(async (request: Request) => {
    const { pathname } = new URL(request.url);
    if (pathname !== endpoint(parent)) throw new Error("请求跨到别的设备：" + pathname);
    if (request.method === "GET") {
      reads.push(pathname);
      return json(current);
    }
    if (request.method !== "PUT") throw new Error("未批准的写入方法：" + request.method);
    csrf = request.headers.get("X-XSRF-TOKEN");
    const body = await request.json() as Change;
    attempts.push(body);
    return put(body);
  }));
});

afterEach(() => {
  wrapper?.unmount();
  vi.unstubAllGlobals();
  document.cookie = "XSRF-TOKEN=; Max-Age=0; Path=/";
});

function render(equipment = archive) {
  const view = mount(EquipmentBasicsEdit, { props: { equipment, onVerified }, global: { plugins: [pinia, ElementPlus] } });
  wrapper = view;
  return view;
}

async function start(view: VueWrapper) {
  await view.get(launch).trigger("click");
  await vi.waitFor(() => expect(view.find(nameInput).exists()).toBe(true));
}

describe("WP-2.8 台账名称与备注维护，复用 Q-539/Q-542 保存契约", () => {
  it("没有服务端 edit 动作或设备权限时不开入口，也不发任何请求", async () => {
    const view = render({ ...archive, availableActions: [] });
    expect(view.find(launch).exists()).toBe(false);
    await view.setProps({ equipment: archive });
    expect(view.find(launch).exists()).toBe(true);
    useAuthStore(pinia).setUser({ id: actor, username: "test", permissions: ["asset:equipment:view"] });
    await flushPromises();
    expect(view.find(launch).exists()).toBe(false);
    expect(reads).toEqual([]);
    expect(attempts).toEqual([]);
  });

  it("从原实物读取新版本，只提交变化字段；有确认、有 CSRF，实际回读才报已保存", async () => {
    let finish!: () => void;
    const save = put;
    put = (body) => new Promise<Response>((resolve) => { finish = () => resolve(save(body)); });
    const view = render();
    await start(view);
    await view.get(nameInput).setValue("新设备名称");
    await view.get(review).trigger("click");
    expect(view.text()).toContain("原设备名称");
    expect(view.text()).toContain("新设备名称");
    expect(attempts).toEqual([]);
    await view.get(confirm).trigger("click");
    await vi.waitFor(() => expect(finish).toBeTypeOf("function"));
    expect(view.text()).not.toContain("已保存并核对");
    finish();
    await vi.waitFor(() => expect(onVerified).toHaveBeenCalledTimes(1));
    // 对话框离场后回送关闭事件，不能抹掉已完成回读的提示。
    view.getComponent(ElDialog).vm.$emit("update:modelValue", false);
    await flushPromises();
    await vi.waitFor(() => expect(view.text()).toContain("已保存并核对档案版本 9"));
    expect(attempts).toEqual([{ version: 8, name: "新设备名称" }]);
    expect(reads).toEqual([endpoint(parent), endpoint(parent)]);
    expect(csrf).toBe("synthetic-test-token");
    expect(onVerified.mock.calls[0]?.[0]).toMatchObject({
      id: parent, version: 9, name: "新设备名称", remark: "保留原备注",
    });
    await view.setProps({ equipment: { ...archive, id: other } });
    expect(view.text()).not.toContain("已保存并核对");
  });

  it("取消不写，只有主动清空已有备注才发送 null", async () => {
    const view = render();
    await start(view);
    await view.get(remarkInput).setValue("先取消的草稿");
    await view.get("[data-equipment-basics-close]").trigger("click");
    expect(attempts).toEqual([]);
    await start(view);
    expect((view.get(remarkInput).element as HTMLTextAreaElement).value).toBe("保留原备注");
    await view.get(remarkInput).setValue("");
    await view.get(review).trigger("click");
    expect(view.text()).toContain("清空备注");
    await view.get(confirm).trigger("click");
    await vi.waitFor(() => expect(view.text()).toContain("已保存并核对"));
    expect(attempts).toEqual([{ version: 8, remark: null }]);
  });

  it("409 只读最新档案，保留并排草稿，不自动重试或覆盖", async () => {
    put = () => {
      current = { ...current, name: "其他人已保存的名称", version: 9 };
      return json({ code: "COMMON-409-VERSION", detail: "记录更新冲突" }, 409);
    };
    const view = render();
    await start(view);
    await view.get(nameInput).setValue("本次草稿名称");
    await view.get(review).trigger("click");
    await view.get(confirm).trigger("click");
    await vi.waitFor(() => expect(view.text()).toContain("其他人已保存的名称"));
    expect(view.text()).toContain("本次草稿名称");
    expect(view.text()).toContain("当前版本 9");
    expect(view.text()).toContain("未覆盖");
    expect(view.find(confirm).exists()).toBe(false);
    expect(attempts).toEqual([{ version: 8, name: "本次草稿名称" }]);
    expect(reads).toEqual([endpoint(parent), endpoint(parent)]);
    expect(onVerified).not.toHaveBeenCalled();
  });

  it("错对象保存回执不报成功，不能盲目再写；范围被撤后清空原值和草稿", async () => {
    put = () => json({ equipmentId: other, version: 9 });
    const view = render();
    await start(view);
    await view.get(nameInput).setValue("未确认的名称");
    await view.get(review).trigger("click");
    await view.get(confirm).trigger("click");
    await vi.waitFor(() => expect(view.text()).toContain("未能确认保存"));
    expect(view.find(confirm).exists()).toBe(false);
    expect(onVerified).not.toHaveBeenCalled();
    await view.get("[data-equipment-basics-close]").trigger("click");
    put = () => json({ detail: "不显示的范围记录" }, 404);
    await start(view);
    await view.get(nameInput).setValue("撤权前的草稿");
    await view.get(review).trigger("click");
    await view.get(confirm).trigger("click");
    await vi.waitFor(() => expect(view.text()).toContain("当前档案已不在可维护范围内"));
    expect(view.text()).not.toContain("撤权前的草稿");
    expect(view.text()).not.toContain("原设备名称");
    expect(view.text()).not.toContain("不显示的范围记录");
    expect(attempts).toHaveLength(2);
  });

  it("切换实物时忽略迟到的提交结果，不发核对旧设备的读请求", async () => {
    let finish!: () => void;
    const save = put;
    put = (body) => new Promise<Response>((resolve) => { finish = () => resolve(save(body)); });
    const view = render();
    await start(view);
    await view.get(remarkInput).setValue("旧设备未完成的修改");
    await view.get(review).trigger("click");
    await view.get(confirm).trigger("click");
    await vi.waitFor(() => expect(finish).toBeTypeOf("function"));
    await view.setProps({ equipment: { ...archive, id: other, equipCode: "EQ0000002", version: 1 } });
    finish();
    await flushPromises();
    expect(view.text()).not.toContain("旧设备未完成的修改");
    expect(view.text()).not.toContain("已保存");
    expect(onVerified).not.toHaveBeenCalled();
    expect(reads).toHaveLength(1);
    expect(attempts).toHaveLength(1);
  });
});
