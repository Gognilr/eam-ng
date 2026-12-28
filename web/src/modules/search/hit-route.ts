import type { components } from "@/api/generated/schema";
import { localRegisteredRoute } from "@/app/router";

type SearchHit = components["schemas"]["Hit"];

// 两处检索共用：只允许已登记菜单的本地落点。设备命中不能错开其他档案。
export function hitRoute(hit: SearchHit): string | undefined {
  if (hit.docType === "EQUIPMENT" && (!hit.docId || hit.detailRoute !== "/asset/equipments/" + hit.docId)) {
    return undefined;
  }
  if (hit.docType === "KB_DOC" && (!hit.docId || hit.detailRoute !== "/knowledge/documents/" + hit.docId)) {
    return undefined;
  }
  return localRegisteredRoute(hit.detailRoute);
}
