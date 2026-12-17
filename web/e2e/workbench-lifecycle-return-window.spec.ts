import { expect, test } from "@playwright/test";

test("AC-LC-007 办理后返回已展开的工作台，并显示服务端更新后的待办", async ({ page, baseURL }) => {
  const origin = baseURL ?? "http://127.0.0.1:5177";
  const uuid = (n: number) => "00000000-0000-4000-8000-" + String(n).padStart(12, "0");
  const records = Array.from({ length: 24 }, (_, i) => ({
    docType: "EQUIP_CHANGE",
    docId: uuid(i + 1),
    title: `退回申请 ${i + 1}`,
    route: "/asset/changes/" + uuid(i + 1),
  }));
  const target = records[21]!;
  const changePath = "/api/v1" + target.route;
  let cancelled = false;
  const limits: number[] = [];
  const cancelBodies: unknown[] = [];
  const detail = () => ({
    id: target.docId,
    docNo: "CONTROLLED-022",
    changeType: "TRANSFER",
    status: cancelled ? "CANCELLED" : "DRAFT",
    version: cancelled ? 8 : 7,
    availableActions: cancelled ? [] : [{ code: "cancel" }],
  });

  await page.route(origin + "/api/**", async (route) => {
    const { pathname: path, searchParams } = new URL(route.request().url());
    if (path === "/api/v1/iam/auth/me") return route.fulfill({ json: {
      id: uuid(99), username: "虚构设备员", permissions: ["asset:change:view", "asset:change:apply"],
      menus: [{ code: "asset-change", name: "变动申请", routePath: "/asset/changes", children: [] }],
    } });
    if (path === "/api/v1/ops/maintenance-notices/current") return route.fulfill({ json: { current: null } });
    if (path === "/api/v1/notify/stream") return route.fulfill({ contentType: "text/event-stream", body: ": ok\n\n" });
    if (path === "/api/v1/approval/todo" || path === "/api/v1/notify/messages") {
      return route.fulfill({ json: { items: [], total: 0 } });
    }
    if (path === "/api/v1/lifecycle/todos") {
      const limit = Number(searchParams.get("limit"));
      limits.push(limit);
      const current = cancelled ? records.filter((record) => record !== target) : records;
      return route.fulfill({ json: current.slice(0, limit) });
    }
    if (path === changePath) return route.fulfill({ json: detail() });
    if (path === changePath + "/actions/cancel" && route.request().method() === "POST") {
      cancelBodies.push(route.request().postDataJSON());
      cancelled = true;
      return route.fulfill({ json: detail() });
    }
    return route.fulfill({ status: 404, json: {} });
  });

  await page.goto(origin);
  await expect(page.getByText("退回申请 20", { exact: true })).toBeVisible();
  await expect(page.getByText("退回申请 21", { exact: true })).toHaveCount(0);
  await page.getByRole("button", { name: "读取更多生命周期待办" }).click();
  await page.getByRole("button", { name: "打开 退回申请 22", exact: true }).click();
  await expect(page.getByText("CONTROLLED-022", { exact: true })).toBeVisible();
  await page.getByRole("button", { name: "撤销", exact: true }).click();
  await page.getByRole("textbox", { name: "撤销原因" }).fill("验证办理后的待办更新");
  await page.getByRole("button", { name: "确认撤销" }).click();
  await expect(page.getByText("申请已撤销。")).toBeVisible();
  await page.getByRole("button", { name: "返回工作台" }).click();
  await expect(page.getByRole("heading", { name: "工作台", exact: true })).toBeVisible();
  await expect(page.getByText("退回申请 23", { exact: true })).toBeVisible();
  await expect(page.getByText("退回申请 22", { exact: true })).toHaveCount(0);
  expect(limits).toEqual([20, 40, 40]);
  expect(cancelBodies).toEqual([{ version: 7, reason: "验证办理后的待办更新" }]);

  await page.goto(origin + "/?lifecycleLimit=4000000");
  await expect(page.getByText("退回申请 21", { exact: true })).toHaveCount(0);
  await expect(page.getByText("退回申请 20", { exact: true })).toBeVisible();
  expect(limits.at(-1)).toBe(20);
});
