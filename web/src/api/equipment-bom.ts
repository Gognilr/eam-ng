import { assetPageSize } from "./asset";
import { client, unwrap } from "./client";

export type BomScope = "equipment" | "model";

export function getBom(scope: BomScope, id: string, page: number, signal: AbortSignal) {
  const request = { params: { path: { id }, query: { page, size: assetPageSize } }, signal };
  return scope === "equipment"
    ? client.GET("/api/v1/asset/equipments/{id}/bom", request).then(unwrap)
    : client.GET("/api/v1/asset/models/{id}/bom", request).then(unwrap);
}

export async function getBomModelName(id: string, classId: string | undefined, signal: AbortSignal) {
  const model = await client.GET("/api/v1/asset/models/{id}", {
    params: { path: { id } }, signal,
  }).then(unwrap);
  if (model.id !== id || (classId && model.classId !== classId) || !model.modelNo?.trim()) {
    throw new Error("无法核对当前型号编号。");
  }
  return { id, number: model.modelNo.trim() };
}
