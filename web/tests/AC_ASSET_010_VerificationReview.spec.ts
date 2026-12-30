import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { flushPromises, mount } from "@vue/test-utils";
import ElementPlus from "element-plus";
import { createPinia, setActivePinia } from "pinia";
import { afterEach, expect, it, vi } from "vitest";
import type { components } from "@/api/generated/schema";
import { registerMenuRoutes, router } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";
import VerificationReviewView from "@/modules/asset/views/VerificationReviewView.vue";

type Row = components["schemas"]["VerificationRecordView"];
const uid = (number: number) => "00000000-0000-4000-8000-" + String(number).padStart(12, "0");
const base = "/api/v1/asset/verify-records";
const pagePath = "/asset/verify-records";
const approval = "/approval/todo";
const menus = [{ code: "test-approval", name: "我的待办", routePath: approval }];
const permission = "asset:verify:review";
const time = "2026-12-27T03:20:00Z";
const actions = [
  { code: "apply", label: "确认核对结果" },
  { code: "reject", label: "驳回核对结果", requiresComment: true },
];
const first: Row = {
  id: uid(10), version: 3, target: { equipmentId: uid(4), equipmentVersion: 3 },
  equipCode: "SYNTH-01", result: "MISMATCH", original: { name: "虚构原档泵", serialNo: "TEST-OLD" },
  proposed: { name: "虚构原档泵", serialNo: "TEST-NEW" }, status: "PENDING",
  verifiedAt: time, receivedAt: time, photos: [], availableActions: actions,
};
const second: Row = { ...first, id: uid(11), equipCode: "SYNTH-02", photos: [], availableActions: [] };
const complete = [{ code: "complete", label: "按批准原件办理" }];

const cleanup: Array<() => void> = [];
afterEach(() => {
  for (const dispose of cleanup.splice(0)) dispose();
  registerMenuRoutes([]);
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

function delayed() {
  let finish!: (response: Response) => void;
  const response = new Promise<Response>((resolve) => { finish = resolve; });
  return { response, finish };
}

async function start(handle: (request: Request, url: URL) => Response | Promise<Response>, permissions = [permission]) {
  const pinia = createPinia();
  setActivePinia(pinia);
  const auth = useAuthStore(pinia);
  auth.setUser({ id: uid(1), menus, permissions });
  registerMenuRoutes([]);
  expect(router.resolve(pagePath).name).toBe("not-available");
  registerMenuRoutes(menus);
  expect(router.resolve(pagePath).name).toBe("asset-verification-review");
  await router.replace("/");
  await router.replace(pagePath);
  const fetch = vi.fn((request: Request) => handle(request, new URL(request.url)));
  vi.stubGlobal("fetch", fetch);
  const queryClient = new QueryClient();
  const view = mount(VerificationReviewView, {
    global: { plugins: [pinia, router, ElementPlus, [VueQueryPlugin, { queryClient }]] },
  });
  cleanup.push(() => { view.unmount(); queryClient.clear(); });
  const button = (label: string) => view.findAll("button").find((node) => node.text() === label);
  async function press(label: string) {
    await vi.waitFor(() => expect(button(label)?.exists()).toBe(true));
    await button(label)!.trigger("click");
  }
  return { view, press, button, fetch, auth };
}

function page(items: Row[], current = 1, total = items.length) {
  return Response.json({ items, page: current, size: 20, total });
}

it("AC-ASSET-010 按服务端分页与范围读取，返回原页，撤权和空页清空旧行", async () => {
  let denied = false;
  const ui = await start((_, url) => {
    if (url.pathname === base) {
      if (denied) return Response.json({}, { status: 403 });
      if (!url.searchParams.has("status")) return page([]);
      expect(url.searchParams.get("status")).toBe("PENDING");
      return url.searchParams.get("page") === "1" ? page([first], 1, 21) : page([second], 2, 21);
    }
    expect(url.pathname).toBe(base + "/" + second.id);
    return Response.json(second);
  });
  await ui.press("下一页");
  await ui.press("SYNTH-02");
  await vi.waitFor(() => expect(ui.view.text()).toContain("原档"));
  expect(router.currentRoute.value.fullPath).toBe(pagePath);
  expect(ui.button("确认核对结果")).toBeUndefined();
  await ui.press("返回核对列表");
  await vi.waitFor(() => expect(ui.view.text()).toContain("2 / 2"));
  denied = true;
  await ui.press("刷新列表");
  await vi.waitFor(() => expect(ui.view.text()).toContain("无权读取现场核对记录"));
  expect(ui.view.text()).not.toMatch(/SYNTH-0[12]/);
  denied = false;
  await ui.view.get('select[aria-label="核对状态"]').setValue("");
  await vi.waitFor(() => expect(ui.view.text()).toContain("当前范围没有核对记录"));
  expect(ui.view.text()).not.toMatch(/SYNTH-0[12]/);
});

it("AC-ASSET-010 仅有提交权的账号不读取专业列表", async () => {
  const ui = await start(() => { throw new Error("不应请求专业列表"); }, ["asset:verify:submit"]);
  await flushPromises();
  expect(ui.view.text()).toContain("无权读取现场核对记录");
  expect(ui.fetch).not.toHaveBeenCalled();
});

it("AC-ASSET-010 同名同版本仍为待核，转交、原人获批与实际生效由原单回执区分", async () => {
  let row = first;
  const writes: unknown[] = [];
  const ack = delayed();
  const ui = await start(async (request, url) => {
    if (url.pathname === base) return page([first]);
    if (request.method === "GET") return Response.json(row);
    writes.push(await request.json());
    if (url.pathname.endsWith("/apply")) return ack.response;
    expect(url.pathname).toBe(base + "/" + first.id + "/actions/complete");
    row = { ...row, version: 5, status: "APPLIED", appliedVersion: 4, availableActions: [] };
    return Response.json(row);
  });
  await ui.press("SYNTH-01");
  await vi.waitFor(() => expect(ui.view.text()).toContain("虚构原档泵"));
  expect(ui.view.text()).not.toContain("已生效");
  expect(ui.view.text()).toContain("现场建议");
  await ui.press("驳回核对结果");
  expect(ui.button("提交办理")?.attributes("disabled")).toBeDefined();
  await ui.press("取消办理");
  await ui.press("确认核对结果");
  await ui.view.get('textarea[aria-label="复核意见"]').setValue("  复核原铭牌  ");
  const confirm = ui.button("提交办理")!;
  await Promise.all([confirm.trigger("click"), confirm.trigger("click")]);
  await vi.waitFor(() => expect(writes).toEqual([{ version: 3, comment: "复核原铭牌" }]));
  row = { ...row, version: 4, status: "REFERRED", reviewId: uid(30), approvalResult: "PENDING", availableActions: [] };
  ack.finish(Response.json(row));
  await vi.waitFor(() => expect(ui.view.text()).toContain("待设备组审批"));
  expect(ui.button("按批准原件办理")).toBeUndefined();
  row = { ...row, approvalResult: "APPROVED", availableActions: complete };
  await ui.press("刷新核对结果");
  await vi.waitFor(() => expect(ui.view.text()).toContain("已批准待本人办理"));
  expect(ui.view.text()).not.toContain("已生效");
  await ui.press("按批准原件办理");
  await ui.press("提交办理");
  await vi.waitFor(() => expect(ui.view.text()).toContain("写回档案版本 4"));
  expect(ui.view.text()).toContain("已生效");
  expect(writes).toEqual([{ version: 3, comment: "复核原铭牌" }, { version: 4, reviewId: uid(30) }]);
});

it("AC-ASSET-010 业务冲突和回执丢失只读回，失去动作后不能误写或补发", async () => {
  let row = first;
  let reads = 0;
  let writes = 0;
  const ui = await start((request, url) => {
    if (url.pathname === base) return page([first]);
    if (request.method === "GET") {
      reads++;
      return Response.json(row);
    }
    if (++writes === 1) return Response.json({}, { status: 409 });
    row = { ...row, version: 4, status: "CONFIRMED", availableActions: [] };
    throw new TypeError("模拟回执断开");
  });
  await ui.press("SYNTH-01");
  await ui.press("确认核对结果");
  await ui.press("提交办理");
  await vi.waitFor(() => expect(ui.view.text()).toContain("核对依据或版本已变化"));
  expect(writes).toBe(1);
  expect(reads).toBe(2);
  await ui.press("确认核对结果");
  await ui.press("提交办理");
  await vi.waitFor(() => expect(ui.view.text()).toContain("仅记录差异"));
  expect(ui.view.text()).toContain("未收到可确认的办理回执");
  expect(ui.button("确认核对结果")).toBeUndefined();
  expect(writes).toBe(2);
  expect(reads).toBe(3);
});

it("AC-ASSET-010 丢回执但原版还可见时锁住同版，重查失权后撤下单据", async () => {
  let hidden = false;
  let writes = 0;
  const ui = await start((request, url) => {
    if (url.pathname === base) return page([first]);
    if (request.method === "POST") {
      writes++;
      throw new TypeError("模拟回执断开");
    }
    return hidden ? Response.json({}, { status: 404 }) : Response.json(first);
  });
  await ui.press("SYNTH-01");
  await ui.press("确认核对结果");
  await ui.press("提交办理");
  await vi.waitFor(() => expect(ui.view.text()).toContain("该版本的办理结果待核实"));
  expect(ui.button("确认核对结果")).toBeUndefined();
  hidden = true;
  await ui.press("刷新核对结果");
  await vi.waitFor(() => expect(ui.view.text()).toContain("核对单不存在或已不在可查看的范围内"));
  expect(ui.view.text()).not.toContain("虚构原档泵");
  expect(ui.button("驳回核对结果")).toBeUndefined();
  expect(writes).toBe(1);
});

it("AC-ASSET-010 切单清空照片预览，换人丢弃迟到详情和文件回执", async () => {
  const photo = { fileId: uid(60), capturedAt: time };
  const anotherActorPhoto = delayed();
  const oldDetail = delayed();
  const drawImage = vi.fn();
  const close = vi.fn();
  const bitmap = vi.fn(async () => ({ width: 100, height: 80, close }));
  vi.stubGlobal("createImageBitmap", bitmap);
  vi.spyOn(HTMLCanvasElement.prototype, "getContext").mockReturnValue({ drawImage } as unknown as CanvasRenderingContext2D);
  let photoReads = 0;
  const ui = await start((request, url) => {
    expect(request.cache).toBe("no-store");
    if (url.pathname === base) return page([first, second]);
    if (url.pathname === base + "/" + first.id) return Response.json({ ...first, photos: [photo] });
    if (url.pathname === base + "/" + second.id) return oldDetail.response;
    expect(url.pathname).toBe("/api/v1/file/files/" + photo.fileId + "/content");
    return ++photoReads === 1
      ? new Response(Uint8Array.of(0xff, 0xd8, 0xff, 0xd9), { headers: { "Content-Type": "image/jpeg" } })
      : anotherActorPhoto.response;
  });
  async function openPhoto() {
    await ui.press("SYNTH-01");
    await ui.press("查看照片 1");
  }
  await openPhoto();
  await vi.waitFor(() => expect(drawImage).toHaveBeenCalledTimes(1));
  const canvas = ui.view.get("canvas").element as HTMLCanvasElement;
  expect(canvas.width).toBe(100);
  expect(close).toHaveBeenCalledTimes(1);
  await ui.press("返回核对列表");
  expect(canvas.width).toBe(0);
  expect(ui.view.find("canvas").exists()).toBe(false);
  await ui.press("SYNTH-02");
  await vi.waitFor(() => expect(ui.fetch.mock.calls.some(([r]) => r.url.endsWith(second.id))).toBe(true));
  await ui.press("返回核对列表");
  await openPhoto();
  await vi.waitFor(() => expect(photoReads).toBe(2));
  ui.auth.setUser({ id: uid(2), menus, permissions: [] });
  oldDetail.finish(Response.json({ ...second, original: { name: "迟到的旧单内容" } }));
  anotherActorPhoto.finish(new Response(Uint8Array.of(0xff, 0xd8, 0xff, 0xd9), { headers: { "Content-Type": "image/jpeg" } }));
  await flushPromises();
  expect(ui.view.text()).toContain("无权读取现场核对记录");
  expect(ui.view.text()).not.toMatch(/虚构原档泵|迟到的旧单内容/);
  expect(ui.view.find("canvas").exists()).toBe(false);
  expect(bitmap).toHaveBeenCalledTimes(1);
});

it("AC-ASSET-010 撤回回执与同单回读不一致时不能显示成功", async () => {
  const row: Row = { ...first, status: "REFERRED", reviewId: uid(48),
    availableActions: [{ code: "withdraw", label: "撤回原申请" }] };
  let submitted = false;
  const ui = await start((request, url) => {
    if (url.pathname === base) return page([row]);
    if (request.method === "POST") {
      submitted = true;
      return Response.json({ ...row, version: 4, approvalResult: "WITHDRAWN" });
    }
    return Response.json(submitted ? { ...row, version: 4, availableActions: [] } : row);
  });
  await ui.press("SYNTH-01");
  await ui.press("撤回原申请");
  await ui.press("提交办理");
  await vi.waitFor(() => expect(ui.view.text()).toContain("未收到可确认的办理回执"));
  expect(submitted).toBe(true);
  expect(ui.view.text()).not.toContain("已读取本次办理结果");
});
