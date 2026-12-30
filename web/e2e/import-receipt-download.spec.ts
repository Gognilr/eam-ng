import { expect, test } from "@playwright/test";

test("AC-IMP：只下载当前回执的 XLSX，不保存换页后迟到的旧文件", async ({ page, baseURL }, testInfo) => {
  const fixture = testInfo.file.replace(/[^/\\]+$/, "fixtures/synthetic-import.xlsx");
  const origin = new URL(baseURL ?? "http://127.0.0.1:5189").origin;
  const id = (n: number) => "00000000-0000-4000-8000-" + String(n).padStart(12, "0");
  const first = id(401), second = id(402), oldFile = id(403), newFile = id(404), errors = id(405);
  const firstFile = "/api/v1/file/files/" + oldFile + "/content";
  const secondFile = "/api/v1/file/files/" + newFile + "/content";
  const errorEndpoint = "/api/v1/imports/jobs/" + second + "/errors";
  const xlsx = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
  const downloads: string[] = [];
  const reads: string[] = [];
  let unlockOld = () => {};
  let oldServed = () => {};
  const hold = new Promise<void>((resolve) => { unlockOld = resolve; });
  const release = new Promise<void>((resolve) => { oldServed = resolve; });
  let badMime = true;
  page.on("download", (file) => downloads.push(file.suggestedFilename()));

  await page.route(origin + "/api/**", async (route) => {
    const request = route.request();
    const path = new URL(request.url()).pathname;
    if (route.request().method() === "GET" && (
      (path === "/api/v1/knowledge/help" && new URL(route.request().url()).searchParams.has("page")) ||
      path === "/api/v1/knowledge/release-notes/unread"
    )) return route.fulfill({ json: [] });
    expect(request.method()).toBe("GET");
    if (path === "/api/v1/iam/auth/me") return route.fulfill({ json: {
      id: id(400), username: "虚构导入人", permissions: [],
      menus: [{ code: "imports", name: "导入中心", routePath: "/imports", children: [] }],
    } });
    if (path === "/api/v1/ops/maintenance-notices/current") return route.fulfill({ json: { current: null } });
    if (path === "/api/v1/notify/stream") return route.fulfill({ contentType: "text/event-stream", body: ": ok\n\n" });
    if (path === "/api/v1/imports/defs") return route.fulfill({ json: [] });
    if (path === "/api/v1/imports/jobs/" + first || path === "/api/v1/imports/jobs/" + second) {
      const isFirst = path.endsWith(first);
      return route.fulfill({ json: {
        id: isFirst ? first : second, status: "DONE", version: 3, defCode: "T07_EQUIPMENT",
        resultFileId: isFirst ? oldFile : newFile, errorFileId: isFirst ? undefined : errors,
      } });
    }
    if (path === firstFile) {
      reads.push(path);
      await hold;
      try {
        await route.fulfill({ contentType: xlsx, path: fixture });
      } catch {
        // 用户已离开回执，浏览器可能先中止。
      } finally {
        oldServed();
      }
      return;
    }
    if (path === errorEndpoint) {
      reads.push(path);
      if (badMime) {
        badMime = false;
        return route.fulfill({ contentType: "text/html", body: "受控页面，不是工作簿" });
      }
      return route.fulfill({ contentType: "Application/Vnd.Openxmlformats-Officedocument.Spreadsheetml.Sheet; charset=binary", path: fixture });
    }
    if (path === secondFile) {
      reads.push(path);
      return route.fulfill({ contentType: "application/octet-stream", path: fixture });
    }
    return route.fulfill({ status: 404, json: { detail: "未配置虚构接口" } });
  });

  await page.goto(origin + "/imports/receipts/" + first);
  await page.getByRole("button", { name: "下载结果", exact: true }).click();
  await expect.poll(() => reads).toEqual([firstFile]);
  await page.getByRole("link", { name: "返回导入中心", exact: true }).click();
  await expect(page).toHaveURL(origin + "/imports");
  unlockOld();
  await release;

  await page.goto(origin + "/imports/receipts/" + second);
  const errorsButton = page.getByRole("button", { name: "下载错误行", exact: true });
  await errorsButton.click();
  await expect(page.getByRole("main").getByRole("alert")).toContainText("没有收到有效的 XLSX 工作簿");
  expect(downloads).toHaveLength(0);
  const firstDownload = page.waitForEvent("download");
  await errorsButton.click();
  expect((await firstDownload).suggestedFilename()).toBe("import-errors.xlsx");
  const secondDownload = page.waitForEvent("download");
  await page.getByRole("button", { name: "下载结果", exact: true }).click();
  expect((await secondDownload).suggestedFilename()).toBe("import-result.xlsx");
  expect(downloads).toEqual(["import-errors.xlsx", "import-result.xlsx"]);
});
