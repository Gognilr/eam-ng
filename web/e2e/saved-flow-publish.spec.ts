import { expect, test } from "@playwright/test";

test("审批流发布只提交当前已保存草稿，不发布屏幕背后的旧版本", async ({ page, baseURL }) => {
  const origin = baseURL ?? "http://127.0.0.1:5177";
  const base = "/api/v1/approval/flows";
  const id = "00000000-0000-4000-8000-000000000001";
  const url = base + "/ONE";
  const flow = {
    flowId: id, versionId: id, versionNo: 1, status: "DRAFT", version: 0,
    definition: { flowCode: "ONE", name: "测试流程", docType: "EQUIP_CHANGE",
      nodes: [{ nodeCode: "N1", nodeName: "旧节点" }] },
  };
  const publishes: unknown[] = [];
  await page.route(origin + "/api/**", async (route) => {
    const path = new URL(route.request().url()).pathname;
    if (path === "/api/v1/iam/auth/me") return route.fulfill({ json: {
      id, username: "虚构配置员", permissions: ["sys:flow:view", "sys:flow:edit", "sys:flow:publish"],
      menus: [{ code: "approval-flow", name: "审批流管理", routePath: "/approval/flows", children: [] }],
    } });
    if (path === "/api/v1/ops/maintenance-notices/current") return route.fulfill({ json: { current: null } });
    if (path === "/api/v1/notify/stream") return route.fulfill({ contentType: "text/event-stream", body: ": ok\n\n" });
    if (path === "/api/v1/approval/admin/stuck" || path === "/api/v1/approval/admin/users/options") return route.fulfill({ json: [] });
    if (path === base) return route.fulfill({ json: [flow] });
    if (path === url && route.request().method() === "PUT") {
      const body = route.request().postDataJSON();
      expect(body.expectedVersion).toBe(0);
      expect(body.definition.nodes[0].nodeName).toBe("新节点");
      flow.definition = body.definition;
      flow.version++;
    }
    if (path === url) return route.fulfill({ json: flow });
    if (path === url + "/actions/publish") {
      publishes.push(route.request().postDataJSON());
      flow.status = "PUBLISHED";
      return route.fulfill({ json: flow });
    }
    return route.fulfill({ status: 404, json: {} });
  });

  await page.goto(origin + "/approval/flows");
  const editor = page.getByRole("textbox", { name: "规范流程定义 JSON" });
  const publish = page.getByRole("button", { name: "发布版本", exact: true });
  await expect(publish).toBeEnabled();
  const saved = await editor.inputValue();
  await editor.fill(saved.replace("旧节点", "新节点"));
  await expect(publish).toBeDisabled();
  expect(publishes).toHaveLength(0);
  await page.getByRole("button", { name: "保存草稿" }).click();
  await expect(publish).toBeEnabled();
  await publish.click();
  const prompt = page.getByRole("dialog", { name: "发布审批流" });
  await prompt.getByRole("textbox").fill("验证已保存的新节点");
  await prompt.getByRole("button", { name: "发布", exact: true }).click();
  await expect(publish).toBeDisabled();
  await expect.poll(() => publishes).toEqual([{ versionId: id, version: 1, changeNote: "验证已保存的新节点" }]);
});
