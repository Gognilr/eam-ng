import { expect, test } from "@playwright/test";

test("发现错误履历后只提交原事件及当前版本，保留原文；失效后仅回读", async ({ page }) => {
  const origin = "http://127.0.0.1:5180";
  const id = (n: number) => "00000000-0000-4000-8000-" + String(n).padStart(12, "0");
  const equipment = { id: id(1), equipCode: "EQ-VOID-FIXTURE", name: "受控设备" };
  const path = "/asset/equipments/" + equipment.id;
  const base = "/api/v1" + path;
  const events = [
    { id: id(10), equipmentId: id(1), eventType: "CUSTOM", title: "误录原文甲", version: 4, voided: false,
      occurredAt: "2026-12-17T02:04:00Z", availableActions: [{ code: "void", name: "作废履历" }] },
    { id: id(11), equipmentId: id(1), eventType: "CUSTOM", title: "并发登记乙", version: 5, voided: false,
      occurredAt: "2026-12-17T01:04:00Z", availableActions: [{ code: "void", name: "作废履历" }] },
    { id: id(12), equipmentId: id(1), eventType: "CUSTOM", title: "无可用动作丙", version: 4, voided: false,
      occurredAt: "2026-12-17T00:04:00Z", availableActions: [] },
  ];
  const posts: { url: string; body: unknown }[] = [];
  let reads = 0;
  let release!: () => void;
  const hold = new Promise<void>((resolve) => { release = resolve; });
  await page.route(origin + "/api/**", async (route) => {
    const url = new URL(route.request().url());
    if (url.pathname === "/api/v1/iam/auth/me") return route.fulfill({ json: {
      id: id(20), username: "受控设备员", permissions: ["asset:equipment:view", "asset:equipment:record"],
      menus: [{ code: "equipment", name: "设备台账", routePath: "/asset/equipments", children: [] }],
    } });
    if (url.pathname === "/api/v1/notify/stream") return route.fulfill({ contentType: "text/event-stream", body: ": ok\n\n" });
    if (url.pathname === "/api/v1/ops/maintenance-notices/current") return route.fulfill({ json: { current: null } });
    if (url.pathname === base) return route.fulfill({ json: equipment });
    if (url.pathname === base + "/timeline") {
      reads++;
      return route.fulfill({ json: { items: events, page: Number(url.searchParams.get("page")), size: 20, total: 3 } });
    }
    if (url.pathname.startsWith(base + "/events/") && route.request().method() === "POST") {
      const body = route.request().postDataJSON();
      posts.push({ url: url.pathname, body });
      if (url.pathname === base + "/events/" + id(10) + "/actions/void") {
        await hold;
        const saved = { ...events[0]!, voided: true, version: 5, availableActions: [], voidReason: body.reason };
        events[0] = saved;
        return route.fulfill({ json: saved });
      }
      events[1] = { ...events[1]!, version: 6, availableActions: [] };
      return route.fulfill({ status: 409, json: { code: "COMMON-409-VERSION", detail: "另一用户已改动" } });
    }
    return route.fulfill({ status: 404, json: { detail: "受控未登记端点" } });
  });
  await page.goto(origin + path);
  const row = (text: string) => page.locator("ol.timeline > li").filter({ hasText: text });
  const open = (label: string) => row(label).getByRole("button", { name: "作废履历", exact: true });
  const dialog = page.getByRole("dialog", { name: "确认作废履历" });
  const reason = dialog.getByRole("textbox", { name: "作废原因" });
  const confirm = dialog.getByRole("button", { name: "确认作废", exact: true });
  await expect(row("无可用动作丙")).toBeVisible();
  await expect(open("无可用动作丙")).toHaveCount(0);
  await open("误录原文甲").click();
  await expect(dialog.getByText("误录原文甲", { exact: true })).toBeVisible();
  await expect(confirm).toBeDisabled();
  await reason.fill("  测试纠正原手工误录  ");
  const started = page.waitForRequest((request) => request.url().includes(id(10) + "/actions/void"));
  await confirm.click();
  await started;
  await expect(confirm).toBeDisabled();
  release();
  await expect(row("误录原文甲").getByText("已作废：测试纠正原手工误录", { exact: false })).toBeVisible();
  await expect(open("误录原文甲")).toHaveCount(0);
  expect(posts).toEqual([{ url: base + "/events/" + id(10) + "/actions/void", body: { version: 4, reason: "测试纠正原手工误录" } }]);

  await open("并发登记乙").click();
  await reason.fill("另一条原因");
  await confirm.click();
  await expect(page.getByRole("status").filter({ hasText: "已变化" })).toBeVisible();
  await expect(open("并发登记乙")).toHaveCount(0);
  expect(posts).toHaveLength(2);
  expect(reads).toBe(3);
});
