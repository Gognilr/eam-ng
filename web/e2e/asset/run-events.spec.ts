import { expect, test, type Page } from "@playwright/test";

const origin = "http://127.0.0.1:5176";
const ledger = "/asset/equipments";
const assetApi = "/api/v1/asset";
const id = "00000000-0000-4000-8000-000000000058";
const eventId = "00000000-0000-4000-8000-000000000059";
const inferenceId = "00000000-0000-4000-8000-000000000060";
const archivePath = ledger + "/" + id;
const runtimePath = archivePath + "/run-events";
const archive = { id, name: "受控泵", equipCode: "EQ-RUNTIME-FIXTURE" };

type Submission = { key: string; body: Record<string, unknown>; path: string };

async function stubRuntime(page: Page, options: { writer?: boolean; loseReceipt?: boolean } = {}) {
  const writer = options.writer ?? true;
  const posts: Submission[] = [];
  let reads = 0;
  let version = 10;
  let voidReason: string | undefined;
  let started = false;
  const event = (at: string, type: string, source = "MANUAL", rowId = eventId) => ({
    id: rowId, equipmentId: id, equipmentVersion: version, version: voidReason ? 1 : 0,
    eventType: type, source, occurredAt: at, recordedAt: "2026-05-02T08:00:00+08:00",
    voided: Boolean(voidReason), voidReason, voidedAt: voidReason ? "2026-05-03T08:00:00+08:00" : undefined,
    needsReview: false, availableActions: writer && !voidReason ? [{ code: "void", label: "作废" }] : [],
  });
  const stopAt = "2026-05-01T02:00:00+08:00";
  const inferredAt = "2026-05-02T05:00:00+08:00";
  const inferred = () => event(inferredAt, "STOP", "INFERRED", inferenceId);
  await page.route(origin + "/api/**", async (route) => {
    const request = route.request();
    const url = new URL(request.url());
    const path = url.pathname;
    if (path === "/api/v1/iam/auth/me") return route.fulfill({ json: {
      id: "00000000-0000-4000-8000-000000000061",
      username: "受控设备员",
      permissions: writer ? ["asset:equipment:view", "asset:run-event:record"] : ["asset:equipment:view"],
      menus: [{ code: "asset-equipment", name: "设备台账", routePath: ledger }],
    } });
    if (path === "/api/v1/notify/stream") return route.fulfill({ contentType: "text/event-stream", body: ": ok\n\n" });
    if (path === "/api/v1/ops/maintenance-notices/current") return route.fulfill({ json: { current: null } });
    if (path === assetApi + "/equipments/ledger") return route.fulfill({ json: {
      items: [archive], page: Number(url.searchParams.get("page")), size: 20, total: 40,
    } });
    if (path === "/api/v1" + archivePath) return route.fulfill({ json: { ...archive, version } });
    if (path === assetApi + "/runtime") {
      expect(url.searchParams.get("equipmentId")).toBe(id);
      reads++;
      return route.fulfill({ json: {
        equipmentId: id, equipmentVersion: version,
        from: url.searchParams.get("from"), to: url.searchParams.get("to"),
        running: Boolean(voidReason), needsReview: false,
        runHours: voidReason ? 7.25 : 6, startCount: 1, cumulativeHours: voidReason ? 9.25 : 8,
        days: [{ day: "2026-04-30", runHours: 4, startCount: 1 }, { day: "2026-05-01", runHours: voidReason ? 3.25 : 2, startCount: 0 }],
        months: [{ month: "2026-04", runHours: 4, startCount: 1 }, { month: "2026-05", runHours: voidReason ? 3.25 : 2, startCount: 0 }],
        availableActions: writer ? [{ code: "start", label: "登记启动" }] : [],
      } });
    }
    if (path === assetApi + "/run-events" && request.method() === "GET") {
      expect(url.searchParams.get("equipmentId")).toBe(id);
      const items = started ? [inferred()] : [event(stopAt, "STOP")];
      return route.fulfill({ json: { items, total: items.length, page: 1, size: 20 } });
    }
    if (path.startsWith(assetApi + "/run-events") && request.method() === "POST") {
      const body = request.postDataJSON() as Submission["body"];
      posts.push({ key: request.headers()["idempotency-key"] ?? "", body, path });
      if (path.endsWith("/actions/void")) {
        voidReason = String(body.reason);
        version++;
        return route.fulfill({ json: event(stopAt, "STOP") });
      }
      if (body.confirmed !== true) return route.fulfill({ status: 409, json: {
        code: "ASSET-033", detail: "上次启动尚未停止，请核对两次启动之间的停止时刻并确认补记",
      } });
      if (!started) {
        version++;
        started = true;
        if (options.loseReceipt) return route.abort("failed");
      }
      return route.fulfill({ status: 201, json: event(String(body.occurredAt), "START") });
    }
    return route.fulfill({ status: 404, json: { detail: "受控样本没有该记录" } });
  });
  return { posts, reads: () => reads };
}

test("AC-ASSET-008 从原筛选进入实物，作废后读取服务端日月及原件", async ({ page }) => {
  const fixture = await stubRuntime(page);
  await page.goto(origin + ledger + "?page=2");
  await page.getByRole("link", { name: archive.equipCode }).click();
  await page.getByRole("link", { name: "运行记录", exact: true }).click();
  await expect(page).toHaveURL(origin + runtimePath);
  await page.getByLabel("统计开始").fill("2026-04-30T20:00");
  await page.getByLabel("统计截止").fill("2026-05-02T00:00");
  const fixedPeriod = page.waitForRequest((request) => {
    const url = new URL(request.url());
    return url.pathname === assetApi + "/runtime"
      && url.searchParams.get("from") === "2026-04-30T20:00:00+08:00"
      && url.searchParams.get("to") === "2026-05-02T00:00:00+08:00";
  });
  await page.getByRole("button", { name: "查询统计" }).click();
  await fixedPeriod;
  await expect(page.getByText("6 小时", { exact: true })).toBeVisible();
  await expect(page.getByRole("table", { name: "按月汇总" }).getByText("2026-05")).toBeVisible();
  await page.getByRole("button", { name: "作废记录" }).click();
  const dialog = page.getByRole("dialog");
  const confirm = dialog.getByRole("button", { name: "确认作废" });
  await expect(confirm).toBeDisabled();
  await dialog.getByLabel("作废原因").fill("受控样本时刻录错");
  await confirm.click();
  await expect(page.getByText("7.25 小时", { exact: true })).toBeVisible();
  await expect(page.getByRole("table", { name: "启停原件" }).getByText("受控样本时刻录错")).toBeVisible();
  expect(fixture.posts).toEqual([{
    key: expect.stringMatching(/^[\da-f-]+$/),
    path: assetApi + "/run-events/" + eventId + "/actions/void",
    body: { equipmentId: id, equipmentVersion: 10, version: 0, reason: "受控样本时刻录错" },
  }]);
  await page.getByRole("button", { name: "返回设备档案" }).click();
  await expect(page).toHaveURL(origin + archivePath);
  await page.getByRole("button", { name: "返回设备台账" }).click();
  await expect(page).toHaveURL(origin + ledger + "?page=2");
});

test("AC-ASSET-008 推断须明确时刻，丢回执按原键与载荷重投", async ({ page }) => {
  const fixture = await stubRuntime(page, { loseReceipt: true });
  await page.goto(origin + runtimePath);
  await page.getByRole("button", { name: "登记启动" }).click();
  const dialog = page.getByRole("dialog");
  await dialog.getByLabel("发生时刻").fill("2026-05-02T06:00");
  await dialog.getByRole("button", { name: "提交登记" }).click();
  const confirm = dialog.getByRole("button", { name: "确认补记并登记" });
  await expect(confirm).toBeDisabled();
  expect(fixture.posts).toHaveLength(1);
  expect(fixture.posts[0]?.body).not.toHaveProperty("inferredStopAt");
  await dialog.getByLabel("补记停止时刻").fill("2026-05-02T05:00");
  await confirm.click();
  await expect(page.getByText("推断", { exact: true })).toBeVisible();
  await page.getByRole("button", { name: "原样重试" }).click();
  await expect(page.getByText("服务器已确认登记，请核对最新统计和启停原件。")).toBeVisible();
  expect(fixture.posts).toHaveLength(3);
  expect(fixture.posts[1]?.key).not.toBe(fixture.posts[0]?.key);
  expect(fixture.posts[1]?.body).toMatchObject({ confirmed: true, inferredStopAt: "2026-05-02T05:00:00+08:00" });
  expect(fixture.posts[2]).toEqual(fixture.posts[1]);
});

test("AC-ASSET-008 只读实物可看原件，历史安装链接不读取运行数据", async ({ page }) => {
  const fixture = await stubRuntime(page, { writer: false });
  await page.goto(origin + runtimePath);
  await expect(page.getByRole("table", { name: "启停原件" })).toBeVisible();
  await expect(page.getByRole("button", { name: /登记启动|登记停止|作废记录/ })).toHaveCount(0);
  const reads = fixture.reads();
  await page.goto(origin + runtimePath + "?installationId=" + eventId);
  await expect(page.getByRole("alert").filter({ hasText: "运行记录按实物查看" })).toBeVisible();
  expect(fixture.reads()).toBe(reads);
  expect(fixture.posts).toHaveLength(0);
});
