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

// B01 §4：新建只传申请事实，当前安装、状态和申请人由服务端冻结。
export function createScrapDraft(equipmentId: string, reason: string, plannedAt?: string) {
  return client.POST("/api/v1/asset/changes", {
    body: { changeType: "SCRAP", equipmentId, reason, plannedAt },
  }).then(unwrap);
}

// 不把未识别动作拼进请求路径。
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

export function executeScrap(id: string, version: number, executedAt: string, reason: string) {
  return client.POST("/api/v1/asset/changes/{id}/actions/execute", {
    params: { path: { id } }, body: { version, executedAt, reason },
  }).then(unwrap);
}

export function getChangeStateLogs(docId: string) {
  return client.GET("/api/v1/lifecycle/state-logs", {
    params: { query: { docType: "EQUIP_CHANGE", docId } },
  }).then(unwrap);
}

export function getChangeApprovals(docId: string) {
  return client.GET("/api/v1/approval/history", {
    params: { query: { docType: "EQUIP_CHANGE", docId } },
  }).then(unwrap);
}
