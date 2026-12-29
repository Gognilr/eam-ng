import { expect, it } from "vitest";
import { requireImportWorkbook } from "@/modules/imports/workbook-download";

// AC-IMP-002 邻近：只构造下载检查会读取的 ZIP 标记和目录，不生成单元格。
function directory(entries: string[]): Blob {
  const names = entries.map((entry) => new TextEncoder().encode(entry));
  const size = names.reduce((bytes, name) => bytes + 46 + name.length, 0);
  const bytes = new ArrayBuffer(4 + size + 22);
  const view = new DataView(bytes);
  view.setUint32(0, 0x04034b50, true);
  let cursor = 4;
  for (const name of names) {
    view.setUint32(cursor, 0x02014b50, true);
    view.setUint16(cursor + 28, name.length, true);
    new Uint8Array(bytes, cursor + 46, name.length).set(name);
    cursor += 46 + name.length;
  }
  view.setUint32(cursor, 0x06054b50, true);
  view.setUint16(cursor + 8, names.length, true);
  view.setUint16(cursor + 10, names.length, true);
  view.setUint32(cursor + 12, size, true);
  view.setUint32(cursor + 16, 4, true);
  return new Blob([bytes], { type: "application/zip" });
}

const manifest = "[Content_Types].xml";
const workbook = "xl/workbook.xml";
it("AC-IMP-002：独立目录项各一次，忽略其他名称", async () => {
  await expect(requireImportWorkbook(directory([workbook, "xl/其他.xml", manifest]))).resolves.toBeUndefined();
});

it.each([
  { names: [manifest] },
  { names: [workbook] },
  { names: [manifest, workbook, manifest] },
  { names: [workbook, workbook, manifest] },
  { names: [manifest, "xl/workbook.bin"] },
  { names: ["[Content_Types].bin", workbook] },
])("AC-IMP-002：缺失、重复或等长伪名拒绝 $names", async ({ names }) => {
  await expect(requireImportWorkbook(directory(names))).rejects.toThrow("有效的 XLSX 工作簿");
});

it("AC-INSP-013 特护模板拒收错误页和非工作簿，月报按请求核对封装", async () => {
  const { requireWordArchive, requireOriginal, requirePdfArchive } = await import("@/modules/imports/workbook-download");
  const word = directory([manifest, "word/document.xml"]);
  await expect(requireImportWorkbook(word)).rejects.toThrow("XLSX");
  await expect(requireWordArchive(word)).resolves.toBeUndefined();
  await expect(requireWordArchive(directory([manifest, workbook]))).rejects.toThrow("Word");
  await expect(requirePdfArchive(word)).rejects.toThrow("PDF");
  await expect(requirePdfArchive(new Blob(["%PDF-1.7\n%%EOF\n"], { type: "application/pdf" }))).resolves.toBeUndefined();
  for (const file of [new Blob(), new Blob(["<html>"], { type: "text/html" }),
    new Blob(["{}"], { type: "application/problem+json" })]) {
    await expect(requireOriginal(file)).rejects.toThrow("原件");
    await expect(requireImportWorkbook(file)).rejects.toThrow("XLSX");
  }
});
