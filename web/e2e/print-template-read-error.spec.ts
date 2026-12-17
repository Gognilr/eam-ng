import { expect, test } from "@playwright/test";

test("WP-1.14 打印模板读取失败时不保留另一模板的票面操作，可重试同一选择", async ({ page, baseURL }) => {
  const origin = baseURL ?? "http://127.0.0.1:5177";
  const base = "/api/v1/print/admin/templates";
  const actor = "00000000-0000-4000-8000-000000000001";
  const prior = {
    id: "00000000-0000-4000-8000-000000000010",
    code: "CONTROLLED_ONE",
    name: "受控模板甲",
    docType: "DEMO_REQ",
  };
  const requested = {
    id: "00000000-0000-4000-8000-000000000020",
    code: "CONTROLLED_TWO",
    name: "受控模板乙",
    docType: "DEMO_REQ",
  };
  const oldVersion = "00000000-0000-4000-8000-000000000011";
  const detail = (row: typeof prior, versionId: string) => ({
    ...row,
    versions: [{
      id: versionId, versionNo: 1, version: 0, status: "PUBLISHED",
      html: "<p>仅示例</p>", sampleModel: {}, availableActions: [],
    }],
  });
  let release!: () => void;
  const waitForFailure = new Promise<void>((resolve) => { release = resolve; });
  let attempts = 0;
  const mutations: string[] = [];
  await page.route(origin + "/api/**", async (route) => {
    const path = new URL(route.request().url()).pathname;
    const method = route.request().method();
    if (path.startsWith("/api/v1/print/") && method !== "GET") mutations.push(method);
    if (path === "/api/v1/iam/auth/me") return route.fulfill({ json: {
      id: actor, username: "虚构配置员", permissions: ["sys:print:edit"],
      menus: [{ code: "print", name: "打印模板", routePath: "/print/templates", children: [] }],
    } });
    if (path === "/api/v1/ops/maintenance-notices/current") return route.fulfill({ json: { current: null } });
    if (path === "/api/v1/notify/stream") return route.fulfill({ contentType: "text/event-stream", body: ": ok\n\n" });
    if (path === base) return route.fulfill({ json: [prior, requested] });
    if (path === `${base}/${prior.id}`) return route.fulfill({ json: detail(prior, oldVersion) });
    if (path.endsWith(`/versions/${oldVersion}/preview`)) {
      return route.fulfill({ json: { html: "<p>受控甲票面</p>" } });
    }
    if (path === `${base}/${requested.id}`) {
      attempts++;
      if (attempts === 1) {
        await waitForFailure;
        return route.fulfill({ status: 503, json: { detail: "受控读取暂时失败" } });
      }
      return route.fulfill({ json: detail(requested, "00000000-0000-4000-8000-000000000021") });
    }
    return route.fulfill({ status: 404, json: {} });
  });

  await page.goto(origin + "/print/templates");
  await page.getByRole("cell", { name: prior.code }).click();
  await page.getByRole("button", { name: "预览已保存版本" }).click();
  const oldPreview = page.locator("iframe[title='打印票面预览']");
  await expect(oldPreview).toBeVisible();

  const reading = page.waitForRequest((req) => req.url().endsWith(`${base}/${requested.id}`));
  await page.getByRole("cell", { name: requested.code }).click();
  await reading;
  try {
    await expect(page.getByRole("heading", { name: prior.name, exact: true })).toHaveCount(0);
    await expect(oldPreview).toHaveCount(0);
    await expect(page.getByText("正在读取打印模板…")).toBeVisible();
  } finally {
    release();
  }
  await expect(page.getByRole("alert").filter({ hasText: "受控读取暂时失败" })).toBeVisible();
  await expect(page.getByRole("button", { name: "预览已保存版本" })).toHaveCount(0);
  await page.getByRole("button", { name: "重试读取" }).click();
  await expect(page.getByRole("heading", { name: requested.name, exact: true })).toBeVisible();
  await expect(page.getByRole("button", { name: "预览已保存版本" })).toBeEnabled();
  expect(attempts).toBe(2);
  expect(mutations).toEqual([]);
});
