import { flushPromises, mount } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia } from "pinia";
import ElementPlus from "element-plus";
import { expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import { useAuthStore } from "@/app/stores/auth";
import PendingApprovals from "@/modules/approval/components/PendingApprovals.vue";

const dialogs = vi.hoisted(() => ({ prompt: vi.fn(), error: vi.fn(), success: vi.fn() }));
vi.mock("element-plus", async (source) => ({
  ...await source<typeof import("element-plus")>(),
  ElMessageBox: { prompt: dialogs.prompt },
  ElMessage: { error: dialogs.error, success: dialogs.success },
}));

const uuid = (n: string) => "00000000-0000-4000-8000-00000000" + n;
const first = uuid("1001"), second = uuid("1002");
const path = "/approval/todo";
const chosen = (id: string) => path + "?taskId=" + id;
function defer() {
  let release!: (payload: { value: string }) => void;
  const answer = new Promise<{ value: string }>((resolve) => { release = resolve; });
  return { answer, release };
}
it("审批意见和二次身份确认不得提交到已换页、切换账号或不再匹配的旧待办", async () => {
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path, name: "approval-todo", component: PendingApprovals }] });
  const pinia = createPinia();
  const auth = useAuthStore(pinia);
  auth.setUser({ id: uuid("1010"), permissions: [] });
  await router.push(chosen(first));
  const cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  let needsCredential = false;
  const posts = vi.fn();
  vi.stubGlobal("fetch", vi.fn(async (req: Request) => {
    const endpoint = new URL(req.url).pathname;
    if (endpoint === "/api/v1/approval/todo") {
      return Response.json({ items: [
        { id: first, docTitle: "第一张真实页面夹具", version: 1, availableActions: ["APPROVE", "REJECT"] },
        { id: second, docTitle: "第二张真实页面夹具", version: 2, availableActions: ["APPROVE"] },
      ], total: 2 });
    }
    expect(req.method).toBe("POST");
    const payload = await req.json();
    posts(endpoint, payload);
    if (needsCredential) {
      needsCredential = false;
      return Response.json({ code: "APV-011", detail: "要求二次验证" }, { status: 422 });
    }
    return Response.json({ taskId: first, status: "DONE" });
  }));
  const view = mount(PendingApprovals, { props: { active: true }, global: {
    plugins: [pinia, router, ElementPlus, [VueQueryPlugin, { queryClient: cache }]],
  } });
  const approve = () => view.findAll(".selected-todo button").find((button) => button.text() === "通过");
  const approveWhenVisible = async () => {
    await vi.waitFor(() => expect(approve()).toBeDefined());
    await approve()!.trigger("click");
  };
  try {
    const delayed = defer();
    dialogs.prompt.mockReturnValueOnce(delayed.answer);
    await approveWhenVisible();
    await router.push(chosen(second));
    await router.push(chosen(first));
    delayed.release({ value: "已切过待办，不属于原意图" });
    await flushPromises();
    expect(posts).not.toHaveBeenCalled();

    const password = defer();
    needsCredential = true;
    dialogs.prompt.mockResolvedValueOnce({ value: "明确本次审批意见" }).mockReturnValueOnce(password.answer);
    await approveWhenVisible();
    await vi.waitFor(() => expect(dialogs.prompt.mock.calls.some((call) => call[1] === "身份确认")).toBe(true));
    expect(posts).toHaveBeenCalledTimes(1);
    auth.setUser({ id: uuid("1011"), permissions: [] });
    password.release({ value: "模拟验证口令" });
    await flushPromises();
    expect(posts).toHaveBeenCalledTimes(1);

    dialogs.prompt.mockResolvedValueOnce({ value: "当前账号重新明确同意" });
    await approveWhenVisible();
    await vi.waitFor(() => expect(posts).toHaveBeenCalledTimes(2));
    expect(posts.mock.calls[1]).toEqual([
      "/api/v1/approval/tasks/" + first + "/actions/approve", { version: 1, opinion: "当前账号重新明确同意" },
    ]);
    const reject = () => view.findAll(".selected-todo button").find((button) => button.text() === "驳回");
    const rejection = defer();
    dialogs.prompt.mockReturnValueOnce(rejection.answer);
    await vi.waitFor(() => expect(reject()).toBeDefined());
    await reject()!.trigger("click");
    await router.push(chosen(second));
    await router.push(chosen(first));
    rejection.release({ value: "已离开原单，不应驳回" });
    await flushPromises();
    expect(posts).toHaveBeenCalledTimes(2);

    dialogs.prompt.mockResolvedValueOnce({ value: "本次明确驳回" });
    await vi.waitFor(() => expect(reject()?.attributes("disabled")).toBeUndefined());
    await reject()!.trigger("click");
    await vi.waitFor(() => expect(posts).toHaveBeenCalledTimes(3));
    expect(posts.mock.calls[2]).toEqual([
      "/api/v1/approval/tasks/" + first + "/actions/reject", { version: 1, opinion: "本次明确驳回" },
    ]);
  } finally {
    view.unmount();
    cache.clear();
    vi.unstubAllGlobals();
    vi.clearAllMocks();
  }
});
