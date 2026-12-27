import { expect, test } from "@playwright/test";

const origin = "http://127.0.0.1:5176";
const board = "/inspection/tasks";
const api = "/api/v1/inspection";
const uid = (suffix: string) => "00000000-0000-4000-8000-" + suffix.padStart(12, "0");
const taskId = uid("1");
const recordId = uid("2");
const equipmentId = uid("3");
const itemId = uid("4");
const team = uid("5");
const routeId = uid("6");
const photoId = uid("7");
const opId = uid("8");
const recordAt = "2026-12-27T08:20:10+08:00";
const receivedAt = "2026-12-27T08:32:00+08:00";
const task = {
  id: taskId,
  version: 4,
  planVersion: 2,
  planName: "虚构东区巡检",
  status: "COMPLETED_LATE",
  targetKind: "ROUTE",
  targetId: routeId,
  execOrgId: team,
  pointDone: 1,
  pointTotal: 2,
  itemDone: 1,
  itemTotal: 2,
  suspicious: true,
};
const record = {
  id: recordId,
  taskId,
  equipmentId,
  checkItemId: itemId,
  itemCode: "VIB",
  pointCode: "RADIAL",
  itemType: "MEASURE",
  valueNum: 0,
  seq: 1,
  level: "WARN",
  opId,
  recordAt,
  receivedAt,
  photoIds: [photoId],
  timeSuspect: true,
  sameValueFlag: true,
};
const history = {
  taskId,
  version: 4,
  nfcAbnormalCount: 1,
  timeSuspect: true,
  assessments: [
    {
      id: uid("9"),
      kind: "MISSED",
      assessedAt: receivedAt,
      missedPoints: [2],
      missedItems: [],
      nfcAbnormalCount: 1,
    },
    {
      id: uid("10"),
      kind: "COMPLETED_LATE",
      assessedAt: receivedAt,
      timing: "LATE",
      missedPoints: [],
      missedItems: [],
      nfcAbnormalCount: 1,
    },
  ],
  actions: [
    {
      opId,
      action: "insp.record.submit",
      seq: 1,
      deviceTime: recordAt,
      receivedAt,
      timing: "DELAYED_UPLOAD",
      timeSuspect: true,
    },
  ],
};

test("AC-INSP-007/009 返回原筛选页，保留漏检原判和补交，按原记录查询单测点", async ({ page }) => {
  const query = new URLSearchParams({
    page: "2",
    team,
    route: routeId,
    from: "2026-12-27",
    to: "2026-12-27",
  });
  let historyVersion = history.version;
  await page.route(origin + "/api/**", async (request) => {
    const { pathname, searchParams } = new URL(request.request().url());
    if (pathname === "/api/v1/iam/auth/me") {
      return request.fulfill({
        json: {
          id: uid("11"),
          username: "虚构班长",
          permissions: ["inspection:task:view", "inspection:record:view"],
          menus: [{ code: "inspection-tasks", name: "巡检任务", routePath: board }],
        },
      });
    }
    if (pathname === api + "/tasks") {
      expect(searchParams.get("page")).toBe("2");
      expect(searchParams.get("execOrgId")).toBe(team);
      expect(searchParams.get("routeId")).toBe(routeId);
      return request.fulfill({ json: { items: [task], page: 2, size: 20, total: 21 } });
    }
    if (pathname === api + "/tasks/statistics") {
      expect(searchParams.get("to")).toBe("2026-12-28T00:00:00+08:00");
      return request.fulfill({
        json: { scheduled: 21, originallyMissed: 1, abnormalTags: 1, delayedUploads: 2 },
      });
    }
    if (pathname === api + "/tasks/" + taskId) {
      return request.fulfill({
        json: {
          task,
          points: [{ id: uid("12"), seq: 1, status: "NFC_ABNORMAL", tooFast: true }],
          snapshot: {
            target: {
              stops: [
                { seq: 1, name: "虚构点一" },
                { seq: 2, name: "虚构点二" },
              ],
            },
            checks: [
              {
                equipmentId,
                items: [
                  {
                    id: itemId,
                    version: 2,
                    item: {
                      name: "振动",
                      code: "VIB",
                      itemType: "MEASURE",
                      unitCode: "mm/s",
                      points: [{ code: "RADIAL", name: "径向" }],
                    },
                  },
                ],
              },
            ],
          },
        },
      });
    }
    if (pathname === api + "/tasks/" + taskId + "/execution") {
      return request.fulfill({ json: { ...history, version: historyVersion } });
    }
    if (pathname === api + "/records") {
      expect(searchParams.get("taskId")).toBe(taskId);
      return request.fulfill({ json: { items: [record], total: 1 } });
    }
    if (pathname === api + "/records/" + recordId) return request.fulfill({ json: record });
    if (pathname === api + "/series") {
      expect(searchParams.get("equipmentId")).toBe(equipmentId);
      expect(searchParams.get("itemCode")).toBe("VIB");
      expect(searchParams.get("pointCode")).toBe("RADIAL");
      return request.fulfill({
        json: [
          {
            recordId: uid("13"),
            taskId: uid("14"),
            checkItemId: itemId,
            pointCode: "RADIAL",
            recordAt: "2026-12-26T08:00:00+08:00",
            value: 2,
            timeSuspect: false,
          },
          {
            recordId,
            taskId,
            checkItemId: itemId,
            pointCode: "RADIAL",
            recordAt,
            value: 0,
            timeSuspect: true,
          },
        ],
      });
    }
    if (pathname === "/api/v1/file/files/" + photoId + "/content") {
      return request.fulfill({
        contentType: "image/png",
        body: Buffer.from(
          "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a2ioAAAAASUVORK5CYII=",
          "base64",
        ),
      });
    }
    if (pathname === "/api/v1/notify/stream")
      return request.fulfill({ contentType: "text/event-stream", body: ": ok\n\n" });
    if (pathname === "/api/v1/ops/maintenance-notices/current")
      return request.fulfill({ json: { current: null } });
    return request.fulfill({ status: 404, json: { detail: "受控样本未提供此项" } });
  });

  await page.goto(origin + board + "?" + query);
  await page.getByRole("link", { name: task.planName }).click();
  await expect(page.getByText("原判 · 漏检", { exact: true })).toBeVisible();
  await expect(page.getByText("补交 · 超时完成", { exact: true })).toBeVisible();
  await expect(page.getByText("间隔可疑", { exact: false }).first()).toBeVisible();
  await expect(page.getByText("漏点 · 虚构点二", { exact: true })).toBeVisible();
  await page.getByText("打卡与收件记录", { exact: true }).click();
  await expect(page.getByText("迟到同步", { exact: false }).first()).toBeVisible();
  await page.getByRole("link", { name: "振动 · 径向" }).click();
  await expect(page.getByText("原判 · 预警", { exact: true })).toBeVisible();
  await expect(page.getByText("连续同值", { exact: false }).first()).toBeVisible();
  await page.getByRole("button", { name: "查看照片 1" }).click();
  await expect(page.getByRole("img", { name: "现场照片 1" })).toHaveAttribute("src", /^blob:/);
  await expect(page.getByText("前次可见读数（所选时段）", { exact: true })).toBeVisible();
  await expect(page.getByRole("img", { name: "同口径读数曲线" })).toHaveCount(0);
  await page.getByRole("link", { name: "返回任务与记录列表" }).click();
  await expect(page.getByRole("img", { name: "现场照片 1" })).toHaveCount(0);
  await page.getByRole("link", { name: "返回巡检任务列表" }).click();
  await expect(page.getByText("2 / 2 · 共 21 项")).toBeVisible();
  expect(new URL(page.url()).searchParams.get("team")).toBe(team);
  expect(new URL(page.url()).searchParams.get("route")).toBe(routeId);
  historyVersion -= 1;
  await page.getByRole("link", { name: task.planName }).click();
  await expect(page.getByRole("alert").filter({ hasText: "版本不一致" })).toBeVisible();
  await expect(page.getByRole("link", { name: "振动 · 径向" })).toHaveCount(0);
});

test("AC-INSP-009 记录菜单独立可达，记录权限不触发任务和执行查询", async ({ page }) => {
  let taskReads = 0;
  await page.route(origin + "/api/**", async (request) => {
    const { pathname, searchParams } = new URL(request.request().url());
    if (pathname === "/api/v1/iam/auth/me")
      return request.fulfill({
        json: {
          id: uid("11"),
          username: "虚构记录查看账号",
          permissions: ["inspection:record:view"],
          menus: [
            { code: "inspection-records", name: "巡检记录", routePath: "/inspection/records" },
          ],
        },
      });
    if (pathname === api + "/records") {
      expect(searchParams.get("from")).toBe("2026-12-27T00:00:00+08:00");
      expect(searchParams.get("page")).toBe("2");
      return request.fulfill({ json: { items: [record], total: 21 } });
    }
    if (pathname === api + "/records/" + recordId) return request.fulfill({ json: record });
    if (pathname === api + "/series") return request.fulfill({ json: [] });
    if (pathname.startsWith(api + "/tasks")) taskReads++;
    if (pathname === "/api/v1/notify/stream")
      return request.fulfill({ contentType: "text/event-stream", body: ": ok\n\n" });
    if (pathname === "/api/v1/ops/maintenance-notices/current")
      return request.fulfill({ json: { current: null } });
    return request.fulfill({ status: 404, json: { detail: "受控样本未提供此项" } });
  });
  await page.goto(origin + "/inspection/records?from=2026-12-27&to=2026-12-27&page=2");
  await page.getByRole("link", { name: "VIB · RADIAL" }).click();
  await expect(page.getByText("原判 · 预警", { exact: true })).toBeVisible();
  await expect(page.getByText("设备名称未确认", { exact: true })).toBeVisible();
  await page.getByRole("link", { name: "返回巡检记录列表" }).click();
  await expect(page.getByText("2 / 2 · 共 21 项")).toBeVisible();
  expect(taskReads).toBe(0);
});
