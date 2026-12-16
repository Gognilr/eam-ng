import { client, unwrap } from "./client";

export type AssetListKind = "equipment" | "change";
export const assetPageSize = 20;

export function getEquipment(id: string) {
  return client.GET("/api/v1/asset/equipments/{id}", { params: { path: { id } } }).then(unwrap);
}

export function getEquipmentTimeline(id: string, page: number) {
  return client.GET("/api/v1/asset/equipments/{id}/timeline", {
    params: { path: { id }, query: { page, size: assetPageSize } },
  }).then(unwrap);
}

export function getChange(id: string) {
  return client.GET("/api/v1/asset/changes/{id}", { params: { path: { id } } }).then(unwrap);
}

export async function listAssets(kind: AssetListKind, page: number) {
  const params = { query: { page, size: assetPageSize } };
  if (kind === "equipment") {
    const pageData = await client.GET("/api/v1/asset/equipments", { params }).then(unwrap);
    return { ...pageData, kind } as const;
  }
  const pageData = await client.GET("/api/v1/asset/changes", { params }).then(unwrap);
  return { ...pageData, kind } as const;
}

// B01 §4：本次只接申请人的提交和撤销，不把未识别动作拼进请求路径。
export function submitChange(id: string, version: number) {
  return client.POST("/api/v1/asset/changes/{id}/actions/submit", {
    params: { path: { id } }, body: { version },
  }).then(unwrap);
}

export function cancelChange(id: string, version: number, reason: string) {
  return client.POST("/api/v1/asset/changes/{id}/actions/cancel", {
    params: { path: { id } }, body: { version, reason },
  }).then(unwrap);
}
