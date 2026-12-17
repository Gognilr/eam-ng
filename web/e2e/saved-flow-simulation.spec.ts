import { expect, test } from "@playwright/test";

test("审批试算只使用当前服务器已保存版本，不混入编辑稿或其他流程", async ({ page }) => {
  const origin = "http://127.0.0.1:5177";
  const id = "00000000-0000-4000-8000-000000000001";
  const base = "/api/v1/approval/flows";
  const flow = (code: "ONE" | "TWO") => ({
    versionId: code === "ONE" ? id : "00000000-0000-4000-8000-000000000002",
    versionNo: 1, status: "PUBLISHED", version: 0,
    definition: {
      flowCode: code, name: code === "ONE" ? "受控流程甲" : "受控流程乙",
      docType: "EQUIP_CHANGE", nodes: [{ nodeCode: "N1", nodeName: "保存节点" }],
    },
  });
  let changed = false;
  let changeWhileSimulating = false;
  let release!: () => void;
  let hold: Promise<void> | undefined;
  let requests = 0;
  await page.route(origin + "/api/**", async (route) => {
    const path = new URL(route.request().url()).pathname;
    if (path === "/api/v1/iam/auth/me") return route.fulfill({ json: {
      id, username: "受控配置人员", permissions: ["sys:flow:view", "sys:flow:edit"],
      menus: [{ code: "approval-flow", name: "审批流管理", routePath: "/approval/flows", children: [] }],
    } });
    if (path === "/api/v1/ops/maintenance-notices/current") return route.fulfill({ json: { current: null } });
    if (path === "/api/v1/notify/stream") return route.fulfill({ contentType: "text/event-stream", body: ": ok\n\n" });
    if (path === "/api/v1/approval/admin/stuck" || path === "/api/v1/approval/admin/users/options") return route.fulfill({ json: [] });
    if (path === base) return route.fulfill({ json: [flow("ONE"), flow("TWO")] });
    if (path === base + "/ONE") return route.fulfill({ json: { ...flow("ONE"), version: changed ? 1 : 0 } });
    if (path === base + "/TWO") return route.fulfill({ json: flow("TWO") });
    if (path === base + "/ONE/actions/simulate") {
      requests++;
      if (hold) await hold;
      if (changeWhileSimulating) changed = true;
      return route.fulfill({ json: { flowCode: "ONE", nodes: [
        { nodeCode: "N1", nodeName: "受控甲试算结果", approvers: [] },
      ] } });
    }
    return route.fulfill({ status: 404, json: { detail: "受控未登记请求" } });
  });

  await page.goto(origin + "/approval/flows");
  const editor = page.getByRole("textbox", { name: "规范流程定义 JSON" });
  const applicant = page.getByRole("textbox", { name: "申请人用户编号" });
  const simulate = page.getByRole("button", { name: "试算", exact: true });
  const result = page.getByText("受控甲试算结果", { exact: true });
  await expect(editor).toHaveValue(/保存节点/);
  const saved = await editor.inputValue();
  await applicant.fill(id);
  await editor.fill(saved.replace("保存节点", "未保存节点"));
  await expect(simulate).toBeDisabled();
  expect(requests).toBe(0);
  await editor.fill(saved);
  await simulate.click();
  await expect(result).toBeVisible();
  await expect(page.getByText("按已保存版本", { exact: false })).toBeVisible();

  hold = new Promise<void>((resolve) => { release = resolve; });
  const requested = page.waitForRequest((req) => req.url().endsWith("/ONE/actions/simulate"));
  await simulate.click();
  await requested;
  await page.getByRole("button", { name: "受控流程乙", exact: false }).click();
  await expect(page.getByRole("heading", { name: "受控流程乙" })).toBeVisible();
  release();
  hold = undefined;
  await expect(result).toHaveCount(0);

  await page.getByRole("button", { name: "受控流程甲", exact: false }).click();
  await expect(page.getByRole("heading", { name: "受控流程甲" })).toBeVisible();
  await expect(simulate).toBeEnabled();
  changeWhileSimulating = true;
  await simulate.click();
  await expect(page.getByRole("alert").filter({ hasText: "已保存版本发生变化" })).toBeVisible();
  await expect(result).toHaveCount(0);
  expect(requests).toBe(3);
});
