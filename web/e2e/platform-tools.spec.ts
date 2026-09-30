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
    page.on("pageerror", (error) => errors.push(error.message));
    page.on("console", (message) => {
      if (message.type() === "error") errors.push(message.text());
    });
    const menus = [
      ["/imports", "导入"],
      ["/print/templates", "打印"],
      ["/search", "检索"],
      ["/ops", "运维"],
    ].map(([routePath, name], index) => ({ code: `controlled-${index}`, routePath, name }));
    await page.route("http://127.0.0.1:5174/api/**", async (route) => {
      const path = new URL(route.request().url()).pathname;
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
              title: "机械密封受控规程",
              snippet: "机械密封受控摘要",
              highlightedSnippet: "<mark>机械密封</mark>受控摘要",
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
        await route.fulfill({ status: 404, json: { detail: "受控测试未登记接口" } });
        return;
      }
      await route.fulfill({ json: data });
    });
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
        await expect(page.getByRole("heading", { name: "机械密封受控规程" })).toBeVisible();
      }
      await expect(page.locator("h1")).toHaveCount(1);
      expect(
        await page.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth + 1),
      ).toBe(true);
      await page.screenshot({
        path: test.info().outputPath(`${heading}-${viewport.width}.png`),
        fullPage: true,
      });
    }
    expect(errors).toEqual([]);
  });
}
