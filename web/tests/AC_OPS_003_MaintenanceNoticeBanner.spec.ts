import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import { afterEach, describe, expect, it, vi } from "vitest";
import { createPinia } from "pinia";
import { useAuthStore } from "@/app/stores/auth";

const currentMaintenanceNotice = vi.hoisted(() => vi.fn());
vi.mock("@/api/ops", () => ({ currentMaintenanceNotice }));

import MaintenanceNoticeBanner from "@/modules/ops/components/MaintenanceNoticeBanner.vue";

describe("AC-OPS-003 maintenance notice banner", () => {
  let wrapper: VueWrapper | undefined;
  let visibilityState = "visible";
  let online = true;

  afterEach(() => {
    wrapper?.unmount();
    wrapper = undefined;
    vi.clearAllTimers();
    vi.useRealTimers();
    vi.resetAllMocks();
    visibilityState = "visible";
    online = true;
  });

  function mountAuthenticatedBanner(): VueWrapper {
    const pinia = createPinia();
    useAuthStore(pinia).setUser({ username: "maintenance-scenario-user", permissions: [], menus: [] });
    return mount(MaintenanceNoticeBanner, { global: { plugins: [pinia] } });
  }

  function installBrowserState(): void {
    Object.defineProperty(document, "visibilityState", {
      configurable: true,
      get: () => visibilityState,
    });
    Object.defineProperty(navigator, "onLine", {
      configurable: true,
      get: () => online,
    });
  }

  it("shows the authenticated user's notice and retains it when polling fails", async () => {
    vi.useFakeTimers();
    installBrowserState();
    currentMaintenanceNotice
      .mockResolvedValueOnce({ current: notice() })
      .mockRejectedValueOnce(new Error("连接中断"));

    wrapper = mountAuthenticatedBanner();
    await flushPromises();

    expect(wrapper.get('[role="status"]').text()).toContain("计划维护");
    expect(wrapper.text()).toContain("系统维护期间暂停写入");

    await vi.advanceTimersByTimeAsync(30_000);
    await flushPromises();

    expect(currentMaintenanceNotice).toHaveBeenCalledTimes(2);
    expect(wrapper.get('[role="status"]').text()).toContain("计划维护");
    expect(wrapper.text()).toContain("状态暂不可确认");
  });

  it("does not poll hidden or offline pages and refreshes after visibility, page, or network recovery", async () => {
    vi.useFakeTimers();
    installBrowserState();
    currentMaintenanceNotice.mockResolvedValue({ current: null });

    wrapper = mountAuthenticatedBanner();
    await flushPromises();
    expect(wrapper.find('[role="status"]').exists()).toBe(false);
    expect(currentMaintenanceNotice).toHaveBeenCalledTimes(1);

    visibilityState = "hidden";
    await vi.advanceTimersByTimeAsync(30_000);
    expect(currentMaintenanceNotice).toHaveBeenCalledTimes(1);

    visibilityState = "visible";
    document.dispatchEvent(new Event("visibilitychange"));
    await flushPromises();
    expect(currentMaintenanceNotice).toHaveBeenCalledTimes(2);

    window.dispatchEvent(new Event("pageshow"));
    await flushPromises();
    expect(currentMaintenanceNotice).toHaveBeenCalledTimes(3);

    online = false;
    await vi.advanceTimersByTimeAsync(30_000);
    expect(currentMaintenanceNotice).toHaveBeenCalledTimes(3);

    online = true;
    window.dispatchEvent(new Event("online"));
    await flushPromises();
    expect(currentMaintenanceNotice).toHaveBeenCalledTimes(4);
  });
});

function notice() {
  return {
    id: "018f0000-0000-7000-8000-000000000001",
    createdAt: "2026-10-02T10:00:00+08:00",
    title: "计划维护",
    plannedStartAt: "2026-10-02T10:10:00+08:00",
    expectedEndAt: "2026-10-02T11:00:00+08:00",
    expectedImpact: "系统维护期间暂停写入",
    securityNote: "维护结束后重新登录",
    waitMinutes: 10,
    status: "ACTIVE",
    startedAt: null,
    endedAt: null,
    version: 0,
  };
}
