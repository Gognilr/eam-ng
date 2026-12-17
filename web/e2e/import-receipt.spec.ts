import { expect, test } from "@playwright/test";

test("确认回应中断后重新进入导入中心，按原任务回读且不补发写入", async ({ page }, info) => {
  const origin = "http://127.0.0.1:5175";
  const id = "00000000-0000-4000-8000-000000000011";
  const uploadId = "00000000-0000-4000-8000-000000000012";
  const resultId = "00000000-0000-4000-8000-000000000013";
  const path = "/api/v1/imports/jobs/" + id;
  const preflight = {
    id, defCode: "T01_ORG", status: "VALIDATED", statusName: "预校验完成", version: 0,
    totalRows: 1, errorRows: 0, availableActions: [{ code: "confirm" }],
    preview: [{ sheetName: "受控表", rowNumber: 3, values: { orgName: "合成组织" } }],
  };
  let confirms = 0;
  let reads = 0;
  let creates = 0;
  let denied = false;
  await page.route(origin + "/api/**", async (route) => {
    const target = new URL(route.request().url()).pathname;
    if (target === "/api/v1/iam/auth/me") return route.fulfill({ json: {
      id, username: "受控导入用户", menus: [{ code: "imports", name: "导入中心", routePath: "/imports", children: [] }],
    } });
    if (target === "/api/v1/notify/stream") return route.fulfill({ contentType: "text/event-stream", body: ": ok\n\n" });
    if (target === "/api/v1/ops/maintenance-notices/current") return route.fulfill({ json: { current: null } });
    if (target === "/api/v1/approval/todo") return route.fulfill({ json: { items: [], total: 0 } });
    if (target === "/api/v1/lifecycle/todos") return route.fulfill({ json: [] });
    if (target === "/api/v1/notify/messages") return route.fulfill({ json: { items: [], total: 0 } });
    if (target === "/api/v1/imports/defs") return route.fulfill({ json: [{ code: "T01_ORG", name: "组织" }] });
    if (target === "/api/v1/file/files") return route.fulfill({ json: { id: uploadId } });
    if (target === "/api/v1/imports/jobs" && route.request().method() === "POST") {
      creates++;
      return route.fulfill({ json: preflight, status: 201 });
    }
    if (target === path + "/actions/confirm" && route.request().method() === "POST") {
      confirms++;
      return route.abort("failed");
    }
    if (target === path && route.request().method() === "GET") {
      reads++;
      return denied ? route.fulfill({ status: 404, json: { detail: "受控对象已不可查" } })
        : route.fulfill({ json: {
          ...preflight, status: "DONE", statusName: "已完成", createdRows: 1, updatedRows: 0,
          failedRows: 0, resultFileId: resultId, availableActions: [], version: 1,
        } });
    }
    return route.fulfill({ status: 404, json: { detail: "未配置的受控请求" } });
  });
  await page.goto(origin + "/imports");
  await page.getByRole("combobox", { name: "导入定义" }).click();
  await page.getByRole("option", { name: "T01_ORG · 组织" }).click();
  await page.locator('input[aria-label="导入工作簿"]').evaluate((element) => {
    const input = element as HTMLInputElement;
    const transfer = new DataTransfer();
    transfer.items.add(new File(["受控夹具"], "受控导入.xlsx", {
      type: "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
    }));
    input.files = transfer.files;
    input.dispatchEvent(new Event("change", { bubbles: true }));
  });
  await page.getByRole("button", { name: "预校验" }).click();
  await page.getByRole("button", { name: "确认导入" }).click();
  await page.getByRole("button", { name: "确认写入" }).click();
  await expect(page.getByText("最新结果尚未核实", { exact: false })).toBeVisible();
  await page.getByRole("link", { name: "返回工作台" }).click();
  await expect(page).toHaveURL(origin + "/");
  await page.getByRole("link", { name: "导入中心", exact: true }).click();
  const recovery = page.getByRole("link", { name: "查看上次确认的导入回执" });
  await expect(recovery).toBeVisible();
  expect(reads).toBe(0);
  await recovery.click();
  await expect(page).toHaveURL(origin + "/imports/receipts/" + id);
  await expect(page.getByText("已完成", { exact: true })).toBeVisible();
  await expect(page.getByRole("button", { name: "下载结果" })).toBeVisible();
  await expect(page.getByRole("button", { name: "确认导入" })).toHaveCount(0);
  await info.attach("只读导入回执-合成数据", { body: await page.screenshot(), contentType: "image/png" });
  await page.reload();
  await expect(page.getByText("已完成", { exact: true })).toBeVisible();
  denied = true;
  await page.getByRole("button", { name: "刷新任务" }).click();
  await expect(page.getByRole("alert")).toContainText("回执已不可访问");
  await expect(page.getByText("合成组织")).toHaveCount(0);
  await expect(page.getByRole("button", { name: "下载结果" })).toHaveCount(0);
  expect(reads).toBe(3);
  expect(creates).toBe(1);
  expect(confirms).toBe(1);
});
