import { test, expect } from "@playwright/test";
const templateId = "00000000-0000-4000-8000-000000000001";
const versionId = "00000000-0000-4000-8000-000000000002";
const version = {
  id: versionId,
  templateId,
  versionNo: 1,
  version: 0,
  status: "DRAFT",
  html: "<p>受控票面</p>",
  css: "",
  layout: { sections: [{ title: "受控分区", fields: [{ path: "title", label: "标题" }] }] },
  sampleModel: { title: "受控模型" },
  availableActions: ["save", "publish"],
};
const template = {
  id: templateId,
  code: "CONTROLLED",
  name: "受控打印模板",
  docType: "DEMO_REQ",
  paper: "A4",
  orientation: "PORTRAIT",
  enabled: true,
  version: 0,
  versions: [version],
  availableActions: [],
};
for (const viewport of [
  { width: 1366, height: 768 },
  { width: 390, height: 844 },
]) {
  test(`platform tools controlled UI ${viewport.width}`, async ({ page }) => {
    await page.setViewportSize(viewport);
    const errors: string[] = [];
    const unregisteredApis: string[] = [];
    page.on("pageerror", (error) => errors.push(error.message));
    page.on("console", (message) => {
      if (message.type() === "error") errors.push(message.text());
    });
    const menuItems = [
      ["/approval/todo", "我的待办"],
      ["/imports", "导入"],
      ["/print/templates", "打印"],
      ["/search", "检索"],
      ["/ops", "运维"],
    ].map(([routePath, name], index) => ({ code: `controlled-${index}`, routePath, name, children: [] }));
    const menus = [{ code: "platform", name: "平台", children: menuItems }];
    await page.route("http://127.0.0.1:5174/api/**", async (route) => {
      const path = new URL(route.request().url()).pathname;
      if (route.request().method() === "GET" && (
        (path === "/api/v1/knowledge/help" && new URL(route.request().url()).searchParams.has("page")) ||
        path === "/api/v1/knowledge/release-notes/unread"
      )) return route.fulfill({ json: [] });
      let data: unknown;
      if (path === "/api/v1/iam/auth/me")
        data = {
          id: templateId,
          username: "CONTROLLED_USER",
          mustChangePassword: false,
          permissions: [
            "sys:print:edit",
            "sys:search:admin",
            "ops:health:view",
            "ops:feedback:handle",
          ],
          menus,
        };
      else if (path === "/api/v1/ops/maintenance-notices/current") data = { current: null };
      else if (path === "/api/v1/approval/todo")
        data = {
          items: [
            {
              id: "00000000-0000-4000-8000-000000000011",
              instanceId: "00000000-0000-4000-8000-000000000012",
              docType: "DEMO_REQ",
              docId: "00000000-0000-4000-8000-000000000013",
              docTitle: "受控审批待办",
              nodeName: "审核",
              createdAt: "2026-10-01T09:00:00Z",
              dueAt: "2026-10-03T09:00:00Z",
              version: 0,
              availableActions: [],
            },
          ],
          total: 1,
        };
      else if (path === "/api/v1/lifecycle/todos")
        data = [
          {
            docType: "DEMO_REQ",
            docId: "00000000-0000-4000-8000-000000000014",
            docNo: "CONTROLLED-LC",
            title: "受控生命周期待办",
            todoType: "REVIEW",
            dueAt: "2026-10-02T09:00:00Z",
            route: "/imports",
          },
        ];
      else if (path === "/api/v1/notify/messages")
        data = {
          items: [
            {
              id: "00000000-0000-4000-8000-000000000015",
              title: "受控站内消息",
              body: "仅用于平台页面验证",
              createdAt: "2026-10-01T09:00:00Z",
              readAt: null,
            },
          ],
          total: 1,
          page: 1,
          size: 10,
        };
      else if (path === "/api/v1/imports/defs")
        data = [{ code: "CONTROLLED", name: "受控导入定义", params: [], dependsOn: [] }];
      else if (path === "/api/v1/print/admin/templates") data = [template];
      else if (path === `/api/v1/print/admin/templates/${templateId}`) data = template;
      else if (path === `/api/v1/print/admin/versions/${versionId}`) {
        data = { ...version, ...route.request().postDataJSON(), version: 1 };
      } else if (path === "/api/v1/search")
        data = {
          items: [
            {
              docType: "DEMO_REQ",
              docId: templateId,
              group: "DOCUMENT",
              title: "机械密封受控规程",
              snippet: "机械密封受控摘要",
              highlightedSnippet: "<mark>机械密封</mark>受控摘要",
              detailRoute: "/imports",
            },
          ],
          total: 1,
          page: 0,
          size: 20,
        };
      else if (path === "/api/v1/ops/feedback") data = [];
      else if (path === "/api/v1/notify/stream") {
        await route.fulfill({
          status: 200,
          contentType: "text/event-stream",
          body: ": controlled\n\n",
        });
        return;
      } else {
        unregisteredApis.push(path);
        await route.fulfill({ status: 404, json: { detail: "受控测试未登记接口" } });
        return;
      }
      await route.fulfill({ json: data });
    });
    await page.goto("http://127.0.0.1:5174/");
    await expect(page.getByRole("heading", { name: "工作台", exact: true })).toBeVisible();
    const workbenchTodos = page.getByRole("list", { name: "当前用户待办" }).locator("li");
    await expect(workbenchTodos.nth(0)).toContainText("受控生命周期待办");
    await expect(workbenchTodos.nth(1)).toContainText("受控审批待办");
    await expect(page.getByRole("list", { name: "当前用户站内消息" })).toContainText("受控站内消息");
    for (const [path, heading] of [
      ["/imports", "导入任务"],
      ["/print/templates", "打印模板"],
      ["/search", "全文检索"],
      ["/ops", "运维与反馈"],
    ]) {
      await page.goto(`http://127.0.0.1:5174${path}`);
      await expect(page.getByRole("heading", { name: heading, exact: true })).toBeVisible();
      if (path === "/print/templates") {
        await page.getByText("受控打印模板", { exact: true }).click();
        await expect(page.getByLabel("模板 HTML")).toHaveValue("<p>受控票面</p>");
        await page.getByRole("button", { name: "保存", exact: true }).click();
        await expect(page.locator('[data-action="save"]')).toBeEnabled();
      }
      if (path === "/search") {
        await page.getByRole("textbox", { name: "检索词" }).fill("机械密封");
        await page.getByRole("button", { name: "检索", exact: true }).click();
        await expect(page.getByRole("cell", { name: "机械密封受控规程" })).toBeVisible();
      }
      await expect(page.locator("h1")).toHaveCount(1);
      expect(
        await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1),
      ).toBe(true);
      await page.screenshot({
        path: test.info().outputPath(`${heading}-${viewport.width}.png`),
        fullPage: true,
      });
      if (path === "/search") {
        await page.keyboard.press("Control+k");
        const palette = page.getByRole("dialog", { name: "全局命令面板" });
        await expect(palette).toBeVisible();
        await palette.getByRole("searchbox", { name: "全局搜索" }).fill("机械密封");
        await expect(palette).toContainText("规程与文档");
        await expect(palette).toContainText("操作");
        await page.keyboard.press("Enter");
        await expect(page).toHaveURL("http://127.0.0.1:5174/imports");
        await expect(page.getByRole("heading", { name: "导入任务", exact: true })).toBeVisible();
      }
    }
    expect(unregisteredApis).toEqual([]);
    expect(errors).toEqual([]);
  });
}
