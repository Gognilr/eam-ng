// 只检测下载的 Office 封装；不展开 XML、读取单元格或证明内容安全。
const xlsxMime = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
const acceptedTypes = new Set(["application/octet-stream", "application/zip", "application/x-zip-compressed", ""]);
// hardcode-ok: ZIP 结构字段长度；1 MiB 和 4096 项只限制浏览器对目录的核查开销。
const maxDirectoryBytes = 1024 * 1024;
const maxEntries = 4096;
const endSize = 22;
const entrySize = 46;
const maxComment = 65_535;
const manifestName = "[Content_Types].xml";
const wordMime = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

async function looksLikeOffice(file: Blob, expectedMime: string, mainPart: string): Promise<boolean> {
  const mime = file.type.split(";")[0]?.trim().toLowerCase() ?? "";
  if ((mime !== expectedMime && !acceptedTypes.has(mime)) || file.size < endSize) return false;
  const start = new DataView(await file.slice(0, 4).arrayBuffer());
  if (start.getUint32(0, true) !== 0x04034b50) return false;

  const tailOffset = Math.max(0, file.size - endSize - maxComment);
  const tail = new DataView(await file.slice(tailOffset).arrayBuffer());
  let eocd = tail.byteLength - endSize;
  for (; eocd >= 0; eocd--) {
    if (tail.getUint32(eocd, true) === 0x06054b50
      && eocd + endSize + tail.getUint16(eocd + 20, true) === tail.byteLength) break;
  }
  if (eocd < 0 || tail.getUint16(eocd + 4, true) || tail.getUint16(eocd + 6, true)) return false;
  const count = tail.getUint16(eocd + 10, true);
  const size = tail.getUint32(eocd + 12, true);
  const offset = tail.getUint32(eocd + 16, true);
  if (!count || count > maxEntries || count !== tail.getUint16(eocd + 8, true)
    || size > maxDirectoryBytes || size < count * entrySize || offset + size !== tailOffset + eocd) return false;

  const directory = await file.slice(offset, offset + size).arrayBuffer();
  const view = new DataView(directory);
  const decode = new TextDecoder();
  let cursor = 0;
  let manifests = 0;
  let documents = 0;
  for (let i = 0; i < count; i++) {
    if (cursor + entrySize > size || view.getUint32(cursor, true) !== 0x02014b50) return false;
    const nameLength = view.getUint16(cursor + 28, true);
    const nameOffset = cursor + entrySize;
    cursor = nameOffset + nameLength + view.getUint16(cursor + 30, true) + view.getUint16(cursor + 32, true);
    if (!nameLength || cursor > size) return false;
    // 两个固定名称只含 ASCII，字符数即 ZIP 目录中的字节数。
    if (nameLength !== manifestName.length && nameLength !== mainPart.length) continue;
    const name = decode.decode(new Uint8Array(directory, nameOffset, nameLength));
    if (name === manifestName) manifests++;
    if (name === mainPart) documents++;
  }
  return cursor === size && manifests === 1 && documents === 1;
}

export async function requireImportWorkbook(file: Blob): Promise<void> {
  if (!await looksLikeOffice(file, xlsxMime, "xl/workbook.xml")) throw new Error("没有收到有效的 XLSX 工作簿，请刷新后重新下载。");
}

export async function requireWordArchive(file: Blob): Promise<void> {
  if (!await looksLikeOffice(file, wordMime, "word/document.xml")) throw new Error("未收到有效的 Word 归档。");
}

export async function requirePdfArchive(file: Blob): Promise<void> {
  const mime = file.type.split(";")[0]?.trim().toLowerCase() ?? "";
  if (!["application/pdf", "application/octet-stream", ""].includes(mime)
    || await file.slice(0, 5).text() !== "%PDF-"
    || !(await file.slice(-1024).text()).trimEnd().endsWith("%%EOF")) {
    throw new Error("未收到有效的 PDF 归档。");
  }
}

export async function requireOriginal(file: Blob): Promise<void> {
  const mime = file.type.split(";")[0]?.trim().toLowerCase() ?? "";
  if (!file.size || ["text/html", "application/xhtml+xml", "application/problem+json"].includes(mime)) {
    throw new Error("未收到有效的移交原件。");
  }
}
