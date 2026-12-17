import { expect, test } from "@playwright/test";

test("设备档案返回第二页台账只定位仍存在的原行，不打断新输入", async ({ page }, info) => {
  const origin = "http://127.0.0.1:5176";
  const ledger = "/asset/equipments";
  const rows = Array.from({ length: 20 }, (_, index) => ({
    id: "00000000-0000-4000-8000-" + String(index + 1).padStart(12, "0"),
    name: "受控设备 " + (index + 1), equipCode: "EQ-FIXTURE-" + (index + 1),
  }));
  const target = rows.at(-1)!;
  const readLedger = "/api/v1/asset/equipments/ledger";
  let deferred: Promise<void> | undefined;
  let release!: () => void;
  let removed = false;
  let fills = 0;
  await page.setViewportSize({ width: 1366, height: 650 });
  await page.route(origin + "/api/**", async (route) => {
    const url = new URL(route.request().url());
    const path = url.pathname;
    if (path === "/api/v1/iam/auth/me") return route.fulfill({ json: {
      id: "00000000-0000-4000-8000-000000000030", username: "受控设备员", permissions: ["asset:equipment:view"],
      menus: [{ code: "asset-equipment", name: "设备台账", routePath: ledger, children: [] }],
    } });
    if (path === "/api/v1/notify/stream") return route.fulfill({ contentType: "text/event-stream", body: ": ok\n\n" });
    if (path === "/api/v1/ops/maintenance-notices/current") return route.fulfill({ json: { current: null } });
    if (path === readLedger) {
      if (deferred) await deferred;
      fills++;
      return route.fulfill({ json: {
        items: removed ? rows.filter((item) => item.id !== target.id) : rows,
        page: Number(url.searchParams.get("page")), size: 20, total: 40,
      } });
    }
    if (path === "/api/v1/asset/equipments/" + target.id) return route.fulfill({ json: target });
    return route.fulfill({ status: 404, json: { detail: "受控样本没有该记录" } });
  });
  const original = page.getByRole("link", { name: target.equipCode });
  const search = page.getByRole("textbox", { name: "位号、设备编码或名称" });
  const back = page.getByRole("button", { name: "返回设备台账" });
  await page.goto(origin + ledger + "?page=2");
  await search.fill("未提交的受控检索稿");
  await original.click();
  await expect(page).toHaveURL(origin + ledger + "/" + target.id);
  await back.click();
  await expect(page).toHaveURL(origin + ledger + "?page=2");
  await expect(original).toBeFocused({ timeout: 2200 });
  await expect(original).toBeInViewport();
  await expect(search).toHaveValue("未提交的受控检索稿");
  expect(fills).toBe(2);
  await info.attach("设备台账-返回原行-合成数据", { body: await page.screenshot(), contentType: "image/png" });

  await original.click();
  await expect(back).toBeVisible();
  deferred = new Promise<void>((resolve) => { release = resolve; });
  await back.click();
  await search.click();
  release();
  deferred = undefined;
  await expect(original).toBeVisible();
  await expect(search).toBeFocused();

  await original.click();
  await expect(back).toBeVisible();
  removed = true;
  await back.click();
  await expect(page.getByRole("link", { name: "EQ-FIXTURE-19" })).toBeVisible();
  await expect(original).toHaveCount(0);
  await expect(page.locator("tbody a:focus")).toHaveCount(0);
  expect(fills).toBe(4);
});
