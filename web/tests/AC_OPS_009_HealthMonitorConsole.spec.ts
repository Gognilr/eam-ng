import { flushPromises, shallowMount, type VueWrapper } from "@vue/test-utils";
import { afterEach, describe, expect, it, vi } from "vitest";
import { createPinia } from "pinia";
import { computed, ref, toValue, type Ref } from "vue";
import ElementPlus from "element-plus";
import { useAuthStore } from "@/app/stores/auth";
import type { components } from "@/api/generated/schema";
import { opsHealthMonitor } from "@/api/ops";

const queryMock = vi.hoisted(() => vi.fn());
vi.mock("@tanstack/vue-query", () => ({
  useQuery: queryMock,
  useQueryClient: () => ({ invalidateQueries: vi.fn() }),
}));
vi.mock("vue-router", () => ({ useRoute: () => ({ path: "/ops" }) }));
import OpsConsoleView from "@/modules/ops/views/OpsConsoleView.vue";

type Monitor = components["schemas"]["HealthMonitorView"];
type QueryOptions = { queryKey: string[]; enabled: Ref<boolean> };

describe("AC-OPS-009 health monitor console with controlled query states", () => {
  let wrapper: VueWrapper | undefined;

  afterEach(() => {
    wrapper?.unmount();
    wrapper = undefined;
    queryMock.mockReset();
    vi.unstubAllGlobals();
  });

  function mountConsole(record: Monitor) {
    const data = ref(record);
    const status = ref("success");
    const fetchStatus = ref("idle");
    const error = ref<Error | null>(null);
    const monitor = {
      data, status, fetchStatus, error,
      isPending: computed(() => status.value === "pending"),
      isFetching: computed(() => fetchStatus.value === "fetching"),
      refetch: vi.fn(),
    };
    queryMock.mockImplementation((options: QueryOptions) => options.queryKey[1] === "health-monitor"
      ? monitor
      : { ...monitor, data: ref(undefined), status: ref("pending"), isPending: ref(true) });
    const pinia = createPinia();
    const auth = useAuthStore(pinia);
    auth.setUser({ username: "controlled-ops-reader", permissions: ["ops:health:view"], menus: [] });
    wrapper = shallowMount(OpsConsoleView, {
      global: { plugins: [pinia, ElementPlus], renderStubDefaultSlot: true },
    });
    return { monitor, auth };
  }

  function record(status: Monitor["status"], observedAt: string | null = null): Monitor {
    return {
      status, observedAt, consecutiveFailures: 0, restartAttempted: false,
      restartSucceeded: false, restartBlocked: false, alarmRequired: status !== "UP",
      notificationRecorded: false,
    };
  }

  it.each([
    { status: "UNKNOWN" },
    { observedAt: undefined },
    { observedAt: "invalid-time" },
    { alarmRequired: undefined },
    { notificationRecorded: "true" },
    { consecutiveFailures: -1 },
    { consecutiveFailures: 101 },
  ])("rejects an incomplete HTTP success rather than presenting it as trusted state: %j", async (changes) => {
    const requests: Request[] = [];
    vi.stubGlobal("fetch", vi.fn(async (request: Request) => {
      requests.push(request);
      return new Response(JSON.stringify({ ...record("UP"), ...changes }), {
        status: 200, headers: { "Content-Type": "application/json" },
      });
    }));
    await expect(opsHealthMonitor()).rejects.toThrow("健康任务响应不完整");
    expect(requests).toHaveLength(1);
    expect(new URL(requests[0]!.url).pathname).toBe("/api/v1/ops/health-monitor");
    expect(requests[0]!.method).toBe("GET");
    expect(requests[0]!.credentials).toBe("same-origin");
  });

  it("displays unavailable and stale records without claiming restart recovery or push delivery", async () => {
    const { monitor } = mountConsole(record("UNAVAILABLE"));
    const section = () => wrapper!.get('[aria-label="健康任务状态"]').text();
    expect(section()).toContain("可信状态不可用");
    expect(section()).toContain("无可信记录");
    expect(section()).not.toContain("已确认恢复");
    expect(section()).toContain("尚未提交");
    expect(section()).toContain("站内告警记录不代表推送送达");
    monitor.data.value = { ...record("STALE", "2026-10-07T10:00:00Z"), notificationRecorded: true };
    await flushPromises();
    expect(section()).toContain("状态已过期");
    expect(section()).toContain("已提交");
    expect(section()).not.toContain("服务存活");
  });

  it("hides a cached success after a failed or paused read", async () => {
    const { monitor } = mountConsole(record("UP", "2026-10-07T10:00:00Z"));
    const section = () => wrapper!.get('[aria-label="健康任务状态"]').text();
    expect(section()).toContain("服务存活");
    monitor.status.value = "error";
    monitor.error.value = new Error("受控读取失败");
    await flushPromises();
    expect(section()).toContain("受控读取失败");
    expect(section()).not.toContain("服务存活");
    monitor.status.value = "success";
    monitor.error.value = null;
    monitor.fetchStatus.value = "paused";
    await flushPromises();
    expect(section()).toContain("当前结果未确认");
    expect(section()).not.toContain("服务存活");
  });

  it("gates the query by the active tab and permission and removes cached state after revocation", async () => {
    const { auth } = mountConsole(record("UP", "2026-10-07T10:00:00Z"));
    const options = queryMock.mock.calls.map(([value]) => value as QueryOptions)
      .find((value) => value.queryKey[1] === "health-monitor")!;
    expect(toValue(options.enabled)).toBe(false);
    wrapper!.findComponent({ name: "ElTabs" }).vm.$emit("update:modelValue", "health");
    await flushPromises();
    expect(toValue(options.enabled)).toBe(true);
    auth.setUser({ username: "controlled-ops-reader", permissions: [], menus: [] });
    await flushPromises();
    expect(toValue(options.enabled)).toBe(false);
    expect(wrapper!.find('[aria-label="健康任务状态"]').exists()).toBe(false);
  });
});
