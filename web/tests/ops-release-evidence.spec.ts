import { flushPromises, mount } from "@vue/test-utils";
import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { createPinia } from "pinia";
import ElementPlus from "element-plus";
import { expect, it, vi } from "vitest";
import { createMemoryHistory, createRouter } from "vue-router";
import { useAuthStore } from "@/app/stores/auth";
import OpsConsoleView from "@/modules/ops/views/OpsConsoleView.vue";

it("AC-OPS-005 只有启动快照权限者也可核验证据；发布与迁移独立请求且不展示脚本或推导升级", async () => {
  const router = createRouter({ history: createMemoryHistory(), routes: [{ path: "/ops", component: OpsConsoleView }] });
  await router.push("/ops");
  const pinia = createPinia();
  const auth = useAuthStore(pinia);
  const setPermissions = (permissions: string[]) => auth.setUser({
    id: "00000000-0000-4000-8000-000000002013", permissions,
  });
  const cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const seen = vi.fn();
  let migrationsValid = false;
  let migrationFailed = false;
  vi.stubGlobal("fetch", vi.fn(async (req: Request) => {
    const path = new URL(req.url).pathname;
    expect(req.method).toBe("GET");
    seen(path);
    if (path === "/api/v1/ops/releases") return Response.json([{
      releaseVersion: "1.2.2", previousVersion: "1.2.1", gitCommit: "773377abcdef",
      buildTime: "2026-12-01T01:00:00Z", firstStartedAt: "2026-12-01T02:00:00Z",
    }]);
    expect(path).toBe("/api/v1/ops/migrations");
    if (migrationFailed) return Response.json({ detail: "不留后台诊断" }, { status: 503 });
    return Response.json({
      artifactVersion: "1.2.3", validationSuccessful: migrationsValid, buildId: "2026-12-02T00:00:00Z",
      migrations: [{ version: "2026120101", script: "/不留脚本绝对路径", checksum: 1024, success: true }],
      diagnostics: "不留后台诊断",
    });
  }));
  setPermissions(["ops:migration:view"]);
  const app = mount(OpsConsoleView, { global: { plugins: [pinia, router, ElementPlus, [VueQueryPlugin, { queryClient: cache }]] } });
  try {
    await flushPromises();
    expect(seen).not.toHaveBeenCalled();
    await app.get("#tab-releases").trigger("click");
    await vi.waitFor(() => expect(app.text()).toContain("启动迁移检查未通过"));
    expect(seen.mock.calls).toEqual([["/api/v1/ops/migrations"]]);
    expect(app.text()).toContain("1.2.3");
    expect(app.text()).not.toContain("发布版本");
    expect(app.text()).not.toContain("不留");
    expect(JSON.stringify(cache.getQueriesData({ queryKey: ["ops", "release-evidence"] }))).not.toContain("不留");

    migrationsValid = true;
    await app.get("[data-refresh-migration-evidence]").trigger("click");
    await vi.waitFor(() => expect(app.text()).toContain("启动迁移检查通过"));
    expect(app.text()).toContain("已应用迁移 1 项");
    expect(app.text()).not.toContain("升级通过");
    setPermissions(["ops:migration:view", "ops:health:view"]);
    await vi.waitFor(() => expect(app.text()).toContain("1.2.2"));
    migrationFailed = true;
    await app.get("[data-refresh-migration-evidence]").trigger("click");
    await vi.waitFor(() => expect(app.text()).toContain("未能取得启动迁移快照"));
    expect(app.text()).not.toContain("启动迁移检查通过");
    expect(app.text()).not.toContain("不留");
    expect(app.text()).toContain("1.2.2");
    setPermissions(["ops:health:view"]);
    await vi.waitFor(() => expect(app.text()).not.toContain("启动迁移快照"));
    expect(app.text()).toContain("1.2.2");
    expect(seen.mock.calls.filter(([path]) => path === "/api/v1/ops/migrations")).toHaveLength(3);
    expect(seen.mock.calls.filter(([path]) => path === "/api/v1/ops/releases")).toHaveLength(1);
  } finally {
    app.unmount();
    cache.clear();
    vi.unstubAllGlobals();
  }
});
