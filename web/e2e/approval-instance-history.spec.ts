import { expect, test } from "@playwright/test";

test("窄窗查看本人已办与抄送的指定审批轮次，撤权和关闭不回显上次意见", async ({ page }) => {
  const origin = "http://127.0.0.1:5178";
  const id = (n: number) => "00000000-0000-4000-8000-" + String(n).padStart(12, "0");
  const doc = { docType: "EQUIP_CHANGE", docId: id(1), docTitle: "受控变动申请" };
  let denied = false;
  let hold: Promise<void> | undefined;
  let release!: () => void;
  const reads: string[] = [];
  const writes: string[] = [];
  await page.setViewportSize({ width: 420, height: 810 });
  await page.route(origin + "/api/**", async (route) => {
    const path = new URL(route.request().url()).pathname;
    if (route.request().method() === "GET" && (
      (path === "/api/v1/knowledge/help" && new URL(route.request().url()).searchParams.has("page")) ||
      path === "/api/v1/knowledge/release-notes/unread"
    )) return route.fulfill({ json: [] });
    if (route.request().method() !== "GET") writes.push(path);
    if (path === "/api/v1/iam/auth/me") return route.fulfill({ json: {
      id: id(5), username: "受控办理人", permissions: [],
      menus: [{ code: "approval", name: "我的审批", routePath: "/approval/todo", children: [] }],
    } });
    if (path === "/api/v1/notify/stream") return route.fulfill({ contentType: "text/event-stream", body: ": ok\n\n" });
    if (path === "/api/v1/ops/maintenance-notices/current") return route.fulfill({ json: { current: null } });
    if (path === "/api/v1/approval/todo") return route.fulfill({ json: { items: [], total: 0 } });
    if (path === "/api/v1/approval/done") return route.fulfill({ json: {
      items: [{ ...doc, id: id(10), instanceId: id(11), nodeName: "受控节点" }], total: 1,
    } });
    if (path === "/api/v1/approval/cc") return route.fulfill({ json: {
      items: [{ ...doc, id: id(20), instanceId: id(21), readAt: null }], total: 1,
    } });
    if (path === "/api/v1/approval/instances/" + id(11) || path === "/api/v1/approval/instances/" + id(21)) {
      const instanceId = path.split("/").at(-1);
      const original = instanceId === id(11);
      reads.push(path);
      if (original && denied) return route.fulfill({ status: 403, json: { detail: "不可访问" } });
      if (original && hold) await hold;
      return route.fulfill({ json: {
        ...doc, id: instanceId, flowVersionNo: original ? 1 : 2, status: "APPROVED",
        history: [{
          id: id(31), instanceId, action: "APPROVE", nodeCode: "NODE1", operatorName: "受控审批人",
          opinion: original ? "已办专有意见" : "抄送轮次独立意见", occurredAt: "2026-12-17T04:00:00Z",
        }],
      } });
    }
    return route.fulfill({ status: 404, json: { detail: "未登记的受控请求" } });
  });
  await page.goto(origin + "/approval/todo");
  const done = page.getByRole("tab", { name: "我的已办" });
  const cc = page.getByRole("tab", { name: "抄送我的" });
  const details = page.getByRole("button", { name: "查看审批经过", exact: true });
  const drawer = page.getByRole("dialog", { name: "审批经过" });
  const close = drawer.getByRole("button", { name: "关闭详情", exact: true });
  await done.click();
  await details.click();
  await expect(drawer.getByText("已办专有意见", { exact: true })).toBeVisible();
  await expect(close).toBeInViewport();
  await close.click();
  denied = true;
  await details.click();
  await expect(drawer.getByRole("alert")).toContainText("当前无法查看该审批记录");
  await expect(drawer.getByText("已办专有意见", { exact: true })).toHaveCount(0);
  await close.click();

  denied = false;
  hold = new Promise<void>((resolve) => { release = resolve; });
  const started = page.waitForRequest((req) => req.url().endsWith("/instances/" + id(11)));
  await details.click();
  await started;
  await close.click();
  await cc.click();
  await details.click();
  await expect(drawer.getByText("抄送轮次独立意见", { exact: true })).toBeVisible();
  const late = page.waitForResponse((response) => response.url().endsWith("/instances/" + id(11)));
  release();
  hold = undefined;
  await late;
  await expect(drawer.getByText("抄送轮次独立意见", { exact: true })).toBeVisible();
  await expect(drawer.getByText("已办专有意见", { exact: true })).toHaveCount(0);
  expect(reads).toEqual([11, 11, 11, 21].map((n) => "/api/v1/approval/instances/" + id(n)));
  expect(writes).toEqual([]);
});
