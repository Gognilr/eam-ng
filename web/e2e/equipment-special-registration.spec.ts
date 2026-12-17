import { expect, test } from "@playwright/test";

test("原设备登记按需只读，未获编辑权限或对象范围变化时不回显证号", async ({ page }) => {
  const origin = "http://127.0.0.1:5179";
  const path = "/asset/equipments";
  const idA = "00000000-0000-4000-8000-000000000001";
  const idB = "00000000-0000-4000-8000-000000000002";
  const authId = "00000000-0000-4000-8000-000000000003";
  const regId = "00000000-0000-4000-8000-000000000004";
  const devices = [
    { id: idA, name: "受控储罐甲", equipCode: "FIXTURE-ONE", specialEquipment: true },
    { id: idB, name: "受控储罐乙", equipCode: "FIXTURE-TWO", specialEquipment: true },
  ];
  const reads: string[] = [];
  const writes: string[] = [];
  let editable = false;
  let revoked = false;
  let delayed: Promise<void> | undefined;
  let release!: () => void;
  await page.route(origin + "/api/**", async (route) => {
    const url = new URL(route.request().url());
    const endpoint = url.pathname;
    if (route.request().method() !== "GET") writes.push(endpoint);
    if (endpoint === "/api/v1/iam/auth/me") return route.fulfill({ json: {
      id: authId, username: "受控设备员", permissions: ["asset:equipment:view", ...(editable ? ["asset:equipment:edit"] : [])],
      menus: [{ code: "asset-equipment", name: "设备台账", routePath: path, children: [] }],
    } });
    if (endpoint === "/api/v1/ops/maintenance-notices/current") return route.fulfill({ json: { current: null } });
    if (endpoint === "/api/v1/notify/stream") return route.fulfill({ contentType: "text/event-stream", body: ": ok\n\n" });
    if (endpoint === "/api/v1" + path + "/ledger") return route.fulfill({ json: { items: devices, page: 1, size: 20, total: 2 } });
    const equipment = devices.find(({ id }) => endpoint === "/api/v1" + path + "/" + id);
    if (equipment) return route.fulfill({ json: equipment });
    if (endpoint.endsWith("/special-reg")) {
      reads.push(endpoint);
      if (revoked) return route.fulfill({ status: 404, json: { detail: "不可查" } });
      if (delayed) await delayed;
      const equipmentId = endpoint.split("/").at(-2);
      return route.fulfill({ json: {
        id: regId, equipmentId, regCertNo: equipmentId === idA ? "FIXTURE-REG-A" : "FIXTURE-REG-B",
        inspectionOrg: "受控检验机构", lastInspectionDate: "2026-11-07", nextInspectionDate: "2027-11-07",
        nextDateManual: true, inspectionConclusion: "受控原结论", attrs: { internal: "不要渲染此技术回执" }, version: 0,
      } });
    }
    return route.fulfill({ status: 404, json: { detail: "未配置受控端点" } });
  });
  const open = page.getByRole("button", { name: "读取特种设备登记" });
  const refresh = page.getByRole("button", { name: "重新读取登记" });
  const card = page.getByRole("region", { name: "特种设备登记" });
  await page.goto(origin + path + "/" + idA);
  await expect(page.getByText("受控储罐甲", { exact: false })).toBeVisible();
  await expect(open).toHaveCount(0);
  expect(reads).toEqual([]);
  editable = true;
  await page.reload();
  await expect(open).toBeVisible();
  expect(reads).toEqual([]);
  await open.click();
  await expect(card.getByText("FIXTURE-REG-A")).toBeVisible();
  await expect(card.getByText("2027-11-07")).toBeVisible();
  await expect(card.getByText("受控原结论")).toBeVisible();
  await expect(card.getByText("不要渲染此技术回执")).toHaveCount(0);
  revoked = true;
  await refresh.click();
  await expect(card.getByRole("alert")).toContainText("当前没有可读取的登记记录");
  await expect(card.getByText("FIXTURE-REG-A")).toHaveCount(0);

  revoked = false;
  delayed = new Promise<void>((resolve) => { release = resolve; });
  const inFlight = page.waitForRequest((request) => request.url().endsWith(idA + "/special-reg"));
  await refresh.click();
  await inFlight;
  await page.getByRole("navigation", { name: "主菜单" }).getByRole("link", { name: "设备台账" }).click();
  await page.getByRole("link", { name: "FIXTURE-TWO" }).click();
  await expect(open).toBeVisible();
  const late = page.waitForResponse((response) => response.url().endsWith(idA + "/special-reg"));
  release();
  delayed = undefined;
  await late;
  await expect(card.getByText("FIXTURE-REG-A")).toHaveCount(0);
  await open.click();
  await expect(card.getByText("FIXTURE-REG-B")).toBeVisible();
  expect(reads).toEqual([idA, idA, idA, idB].map((id) => "/api/v1" + path + "/" + id + "/special-reg"));
  expect(writes).toEqual([]);
});
