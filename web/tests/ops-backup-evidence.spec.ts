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
  const runs = [
    { id: "db", kind: "DB_FULL", status: "OK", startedAt: "2026-01-03T01:00:00Z", finishedAt: "2026-01-03T02:00:00Z", target: "do-not-render-target" },
    { id: "restore-failed", kind: "RESTORE_TEST", status: "FAILED", startedAt: "2026-01-03T00:00:00Z", sourceFile: "do-not-render-source" },
    { id: "restore-old-ok", kind: "RESTORE_TEST", status: "OK", startedAt: "2026-01-02T00:00:00Z", finishedAt: "2026-01-02T01:00:00Z" },
  ];
  const handler = vi.fn(async (request: Request) => {
    expect(request.method + " " + new URL(request.url).pathname).toBe("GET /api/v1/ops/backups");
    if (answer === "error") return Response.json({ title: "Not available" }, { status: 403 });
    return Response.json({
      state: { overdue: false, lastSuccess: "2026-01-03T02:00:00Z", thresholdMinutes: 1560 },
      runs: answer === "empty" ? runs.slice(0, 1) : runs,
    });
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
    expect(restore().text()).toContain("失败");
    expect(restore().text()).toContain("2026-01-03 08:00");
    expect(restore().text()).not.toContain("2026-01-02");
    expect(pane.text()).not.toContain("do-not-render");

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
    deny();
    await vi.waitFor(() => expect(app.find("#pane-backups").exists()).toBe(false));
  } finally {
    app.unmount();
    cache.clear();
    onlineManager.setOnline(wasOnline);
    vi.unstubAllGlobals();
  }
});
