import { mount } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia } from "pinia";
import ElementPlus from "element-plus";
import { expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import { useAuthStore } from "@/app/stores/auth";
import OpsConsoleView from "@/modules/ops/views/OpsConsoleView.vue";
import ScheduledJobsPanel from "@/modules/ops/components/ScheduledJobsPanel.vue";

it.each([
  [499, "合成拒绝"],
  [500, "无法确认是否已受理"],
] as const)("AC-SCHEDULE-002：手动请求返回 %i 时只回读，不重投", async (status, expected) => {
  const cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const requests: string[] = [];
  vi.stubGlobal("fetch", vi.fn(async (req: Request) => {
    requests.push(req.method + " " + new URL(req.url).pathname);
    return req.method === "POST"
      ? Response.json({ detail: "合成拒绝" }, { status })
      : Response.json([{ code: "fixture", enabled: true, availableActions: ["run"], recentExecutions: [] }]);
  }));
  const panel = mount(ScheduledJobsPanel, {
    props: { canRun: true },
    global: { plugins: [createPinia(), ElementPlus, [VueQueryPlugin, { queryClient: cache }]] },
  });
  try {
    const run = () => panel.findAll("button").find((b) => b.text() === "手动执行");
    await vi.waitFor(() => expect(run()).toBeDefined());
    await run()!.trigger("click");
    await vi.waitFor(() => expect(panel.text()).toContain(expected));
    expect(panel.text()).not.toContain("已执行成功");
    expect(requests).toEqual(["GET /api/v1/ops/jobs", "POST /api/v1/ops/jobs/fixture/actions/run", "GET /api/v1/ops/jobs"]);
  } finally {
    panel.unmount();
    cache.clear();
    vi.unstubAllGlobals();
  }
});

it("AC-SCHEDULE-002：202 只确认受理；独立执行记录标定时与手动，读失败不复用动作", async () => {
  const cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/ops", component: OpsConsoleView }] });
  await router.push("/ops");
  const pinia = createPinia();
  useAuthStore(pinia).setUser({ id: "operator", permissions: ["ops:job:view", "ops:job:run"] });
  const code = "fixture.reconcile";
  const receipt = "b348a083-d271-449c-91d7-1dfafed80708";
  let sent = 0;
  let phase: "ready" | "accepted" | "latest" | "failed-read" = "ready";
  let accepted: ((response: Response) => void) | undefined;
  vi.stubGlobal("fetch", vi.fn(async (req: Request) => {
    const { pathname } = new URL(req.url);
    if (req.method === "POST" && pathname === "/api/v1/ops/jobs/" + code + "/actions/run") {
      sent++;
      return new Promise<Response>((resolve) => { accepted = resolve; });
    }
    if (pathname !== "/api/v1/ops/jobs") throw new Error("未登记的请求：" + pathname);
    if (phase === "failed-read") return Response.json({ detail: "虚构通讯故障" }, { status: 503 });
    return Response.json([{ code, ownerModule: "fixture", enabled: true,
      availableActions: phase === "accepted" ? [] : ["run"],
      recentExecutions: phase === "latest" ? [
        { id: "latest", status: "FAILED", startedAt: "2026-10-18T09:00:00Z", finishedAt: "2026-10-18T09:02:00Z", manual: true },
        { id: "older", status: "OK", startedAt: "2026-10-18T08:00:00Z", finishedAt: "2026-10-18T08:02:00Z", manual: false },
      ] : [] }]);
  }));
  const app = mount(OpsConsoleView, { global: { plugins: [router, pinia, ElementPlus, [VueQueryPlugin, { queryClient: cache }]] } });
  const jobs = () => app.get("#pane-jobs");
  const run = () => jobs().findAll("button").find((button) => button.text() === "手动执行");
  try {
    await app.get("#tab-jobs").trigger("click");
    await vi.waitFor(() => expect(run()).toBeDefined());
    await run()!.trigger("click");
    await vi.waitFor(() => expect(accepted).toBeDefined());
    await run()?.trigger("click");
    expect(sent).toBe(1);
    phase = "accepted";
    accepted!(Response.json({ id: receipt }, { status: 202 }));
    await vi.waitFor(() => expect(jobs().text()).toContain(receipt));
    expect(jobs().text()).toContain("已受理");
    expect(jobs().text()).not.toContain("已执行成功");
    await vi.waitFor(() => expect(run()).toBeUndefined());

    phase = "latest";
    await cache.invalidateQueries({ queryKey: ["ops", "jobs"] });
    await vi.waitFor(() => expect(run()).toBeDefined());
    expect(jobs().text()).toContain("历史执行");
    expect(jobs().text()).toContain("执行失败");
    expect(jobs().text()).toContain("定时触发");

    phase = "failed-read";
    await cache.invalidateQueries({ queryKey: ["ops", "jobs"] });
    await vi.waitFor(() => expect(jobs().text()).toContain("任务读取失败"));
    expect(run()).toBeUndefined();
    expect(sent).toBe(1);
  } finally {
    accepted?.(Response.json({ id: receipt }, { status: 202 }));
    app.unmount();
    cache.clear();
    vi.unstubAllGlobals();
  }
});
