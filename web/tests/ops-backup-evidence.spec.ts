import { flushPromises, mount } from "@vue/test-utils";
import { onlineManager, QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia } from "pinia";
import ElementPlus from "element-plus";
import { expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import { useAuthStore } from "@/app/stores/auth";
import OpsConsoleView from "@/modules/ops/views/OpsConsoleView.vue";

it("AC-OPS-006：备份成功不会覆盖最新恢复失败；离线、撤权、无记录均不冒充验收通过", async () => {
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/ops", component: OpsConsoleView }] });
  await router.push("/ops");
  const pinia = createPinia();
  const auth = useAuthStore(pinia);
  const cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const allow = () => auth.setUser({ id: "backup-reader", permissions: ["ops:backup:view"] });
  const deny = () => auth.setUser({ id: "no-backup-access", permissions: [] });
  let answer = "records";
  let serverTime = "Sat, 03 Jan 2026 16:30:00 GMT";
  const runs = [
    { id: "incr", kind: "DB_INCR", status: "OK", startedAt: "2026-01-03T16:10:00Z", finishedAt: "2026-01-03T16:20:00Z" },
    { id: "failed", kind: "DB_FULL", status: "FAILED", startedAt: "2026-01-03T16:00:00Z" },
    { id: "db", kind: "DB_FULL", status: "OK", startedAt: "2026-01-03T01:00:00Z", finishedAt: "2026-01-03T02:00:00Z", sizeBytes: 100, target: "do-not-render-target" },
    { id: "restore-failed", kind: "RESTORE_TEST", status: "FAILED", startedAt: "2026-01-03T00:00:00Z", sourceFile: "do-not-render-source" },
    { id: "files", kind: "FILES", status: "OK", startedAt: "2026-01-02T11:00:00Z", finishedAt: "2026-01-02T11:01:00Z",
      target: "online-files-2026", message: "在线文件 2026 年 · 1 个分类 · 2 个文件", sizeBytes: 40 },
    { id: "archive", kind: "FILES", status: "OK", target: "archive-files-2025", message: "do-not-render" },
    { id: "restore-old-ok", kind: "RESTORE_TEST", status: "OK", startedAt: "2026-01-02T00:00:00Z", finishedAt: "2026-01-02T01:00:00Z" },
  ];
  const handler = vi.fn(async (request: Request) => {
    expect(request.method + " " + new URL(request.url).pathname).toBe("GET /api/v1/ops/backups");
    if (answer === "error") return Response.json({ title: "Not available" }, { status: 403 });
    return Response.json({
      state: {
        overdue: answer === "limited",
        lastSuccess: answer === "bound" ? "2026-01-03T16:02:00Z" : answer === "catchup" ? "2026-01-03T16:01:00Z"
          : answer === "limited" ? "2026-01-02T01:00:00Z" : "2026-01-03T02:00:00Z",
        thresholdMinutes: 1560,
        evaluatedDay: "2026-01-04",
        dailyFull: ["bound", "other-day", "partial"].includes(answer) ? {
          plannedDay: answer === "other-day" ? "2026-01-03" : "2026-01-04",
          runId: "b53eba1d-28a8-4a44-9c0b-2711b02693a8", backupId: "20260104-0001-full",
          backupManifestSha256: answer === "partial" ? "" : "a".repeat(64), finishedAt: "2026-01-03T16:02:00Z",
        } : null,
      },
      runs: answer === "limited" ? Array.from({ length: 100 }, (_, id) => ({ ...runs[0], id: String(id) }))
        : answer === "catchup"
          ? [runs[0], { ...runs[2], startedAt: "2026-01-03T15:59:00Z", finishedAt: "2026-01-03T16:01:00Z" }]
          : answer === "empty" ? runs.slice(2, 3) : runs,
    }, { headers: { Date: serverTime } });
  });
  const wasOnline = onlineManager.isOnline();
  onlineManager.setOnline(true);
  vi.stubGlobal("fetch", handler);
  deny();
  const app = mount(OpsConsoleView, { global: { plugins: [router, pinia, ElementPlus, [VueQueryPlugin, { queryClient: cache }]] } });
  try {
    await flushPromises();
    expect(app.find("#tab-backups").exists()).toBe(false);
    expect(handler).not.toHaveBeenCalled();
    allow();
    await flushPromises();
    await app.get("#tab-backups").trigger("click");
    const pane = app.get("#pane-backups");
    const database = () => pane.get('[aria-label="数据库备份状态"]');
    const restore = () => pane.get('[aria-label="最近恢复演练记录"]');
    await vi.waitFor(() => expect(database().text()).toContain("2026-01-03 10:00"));
    expect(pane.get('[aria-label="日常文件范围"]').text()).toContain("1 个分类 · 2 个文件");
    expect(restore().text()).toContain("失败");
    expect(restore().text()).toContain("2026-01-03 08:00");
    expect(restore().text()).not.toContain("2026-01-02");
    expect(pane.text()).not.toContain("do-not-render");
    const today = () => pane.get('[aria-label="当日数据库全备"]').text();
    const started = () => pane.get('[aria-label="当日启动的全备报告"]').text();
    const checkPlan = () => {
      expect(today()).toContain("计划日待核");
      expect(today()).not.toMatch(/成功|失败|2026-/);
    };
    checkPlan();
    expect(started()).toContain("2026-01-04");
    expect(started()).toContain("失败");
    expect(started()).not.toContain("成功");
    serverTime = "Sat, 03 Jan 2026 03:00:00 GMT";
    await cache.invalidateQueries({ queryKey: ["ops", "backups"] });
    await vi.waitFor(() => expect(started()).toContain("成功"));

    expect(started()).toContain("2026-01-03 10:00");
    checkPlan();
    serverTime = "Sat, 03 Jan 2026 16:30:00 GMT";
    answer = "catchup";
    await cache.invalidateQueries({ queryKey: ["ops", "backups"] });
    await vi.waitFor(() => expect(database().text()).toContain("2026-01-04 00:01"));
    expect(started()).toContain("未见当日全备记录");
    checkPlan();
    answer = "limited";
    await cache.invalidateQueries({ queryKey: ["ops", "backups"] });
    await vi.waitFor(() => expect(database().text()).toContain("超过配置时限"));
    expect(started()).toContain("未见当日全备记录");
    checkPlan();

    for (const sample of ["other-day", "partial"]) {
      answer = sample;
      await cache.invalidateQueries({ queryKey: ["ops", "backups"] });
      checkPlan();
    }
    answer = "bound";
    await cache.invalidateQueries({ queryKey: ["ops", "backups"] });
    await vi.waitFor(() => expect(today()).toContain("20260104-0001-full"));
    expect(today()).toContain("2026-01-04");
    expect(today()).toContain("b53eba1d-28a8-4a44-9c0b-2711b02693a8");
    expect(today()).toContain("a".repeat(64));
    onlineManager.setOnline(false);
    await vi.waitFor(() => expect(pane.text()).toContain("尚未核对当前备份和恢复记录"));
    expect(pane.find('[aria-label="最近恢复演练记录"]').exists()).toBe(false);
    answer = "error";
    onlineManager.setOnline(true);
    await cache.invalidateQueries({ queryKey: ["ops", "backups"] });
    await vi.waitFor(() => expect(pane.text()).toContain("备份记录读取失败"));
    expect(pane.text()).not.toContain("2026-01-03");

    answer = "empty";
    const retry = pane.findAll("button").find((button) => button.text() === "重试读取");
    expect(retry).toBeDefined();
    await retry!.trigger("click");
    await vi.waitFor(() => expect(restore().text()).toContain("近 100 条记录中未见恢复演练，不代表已通过恢复验证。"));
    expect(started()).toContain("未见当日全备记录");
    checkPlan();
    deny();
    await vi.waitFor(() => expect(app.find("#pane-backups").exists()).toBe(false));
  } finally {
    app.unmount();
    cache.clear();
    onlineManager.setOnline(wasOnline);
    vi.unstubAllGlobals();
  }
});
