import { expect, test } from "@playwright/test";

test("通知偏好只保存亲自改动的项；读失败、取消和写失败都不覆盖设置", async ({ page }, info) => {
  const writes: unknown[] = [];
  let failRead = true;
  let failWrite = true;
  let releaseRead!: () => void;
  let gate: Promise<void> | undefined = new Promise<void>((resolve) => { releaseRead = resolve; });
  await page.route("http://127.0.0.1:5174/api/**", async (route) => {
    const path = new URL(route.request().url()).pathname;
    if (route.request().method() === "GET" && (
      (path === "/api/v1/knowledge/help" && new URL(route.request().url()).searchParams.has("page")) ||
      path === "/api/v1/knowledge/release-notes/unread"
    )) return route.fulfill({ json: [] });
    if (path === "/api/v1/iam/auth/me") return route.fulfill({ json: {
      id: "00000000-0000-4000-8000-000000000011", username: "受控用户", menus: [
        { code: "notify.messages", name: "消息", routePath: "/notify/messages", children: [] },
      ], permissions: [],
    } });
    if (path === "/api/v1/notify/stream") return route.fulfill({ contentType: "text/event-stream", body: ": ok\n\n" });
    if (path === "/api/v1/ops/maintenance-notices/current") return route.fulfill({ json: { current: null } });
    if (path === "/api/v1/notify/messages") return route.fulfill({ json: { items: [], page: 1, size: 20, total: 0 } });
    if (path !== "/api/v1/notify/prefs") throw new Error("未登记：" + path);
    if (route.request().method() === "PUT") {
      writes.push(route.request().postDataJSON());
      return failWrite ? route.fulfill({ status: 409, json: { detail: "受控写入失败" } }) : route.fulfill({ status: 204 });
    }
    if (gate) { await gate; gate = undefined; }
    return failRead ? route.fulfill({ status: 503, json: { detail: "受控读取失败" } })
      : route.fulfill({ json: [{ category: "DUE", channels: [] }] });
  });
  await page.goto("http://127.0.0.1:5174/notify/messages");
  const open = page.getByRole("button", { name: "通知设置" });
  const dialog = page.getByRole("dialog", { name: "通知设置" });
  const save = dialog.getByRole("button", { name: "保存" });
  const due = dialog.getByRole("checkbox", { name: "到期提醒 App 推送" });
  const result = dialog.getByRole("checkbox", { name: "结果通知 App 推送" });
  await open.click();
  await expect(save).toBeDisabled();
  releaseRead();
  await expect(dialog.getByText("受控读取失败", { exact: false })).toBeVisible();
  await expect(save).toBeDisabled();
  failRead = false;
  await dialog.getByRole("button", { name: "重新读取" }).click();
  await expect(due).not.toBeChecked();
  await expect(result).toBeChecked();
  await expect(save).toBeDisabled();
  await dialog.getByText("到期提醒 App 推送", { exact: true }).click();
  await expect(due).toBeChecked();
  await dialog.getByRole("button", { name: "取消" }).click();
  await open.click();
  await expect(due).not.toBeChecked();
  await expect(result).toBeChecked();
  expect(writes).toHaveLength(0);
  await dialog.getByText("结果通知 App 推送", { exact: true }).click();
  await expect(result).not.toBeChecked();
  await save.click();
  await expect(dialog.getByText("受控写入失败", { exact: false })).toBeVisible();
  await expect(result).not.toBeChecked();
  await info.attach("通知设置-写失败保留草稿", { body: await page.screenshot(), contentType: "image/png" });
  failWrite = false;
  await save.click();
  await expect(dialog).not.toBeVisible();
  expect(writes).toEqual([[{ category: "RESULT", channels: [] }], [{ category: "RESULT", channels: [] }]]);
});
