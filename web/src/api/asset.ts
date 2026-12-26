import { client, unwrap } from "./client";
import type { components, paths } from "./generated/schema";

export type AssetLabelRequest = components["schemas"]["AssetLabelRequest"];
export function createAssetLabels(body: AssetLabelRequest, signal: AbortSignal) {
  return client.POST("/api/v1/asset/labels", { body, signal }).then(unwrap);
}

export type AssetListKind = "equipment" | "change";
export const assetPageSize = 20;

export function getEquipment(id: string) {
  return client.GET("/api/v1/asset/equipments/{id}", { params: { path: { id } } }).then(unwrap);
}

export function getEquipmentTimeline(id: string, page: number, eventType?: string, signal?: AbortSignal) {
  return client.GET("/api/v1/asset/equipments/{id}/timeline", {
    signal,
    params: { path: { id }, query: { page, size: assetPageSize, eventType } },
  }).then(unwrap);
}

export function getChange(id: string, signal?: AbortSignal) {
  return client.GET("/api/v1/asset/changes/{id}", {
    params: { path: { id } },
    ...(signal ? { signal, cache: "no-store" } : {}),
  }).then(unwrap);
}

type LedgerQuery = NonNullable<paths["/api/v1/asset/equipments/ledger"]["get"]["parameters"]["query"]>;
export type LedgerFilters = Pick<LedgerQuery, "q" | "locationId" | "classId" | "history">;

export async function listAssets(kind: AssetListKind, page: number, filters: LedgerFilters = {}) {
  const params = { query: { page, size: assetPageSize } };
  if (kind === "equipment") {
    const pageData = await client.GET("/api/v1/asset/equipments/ledger", {
      params: { query: { ...filters, ...params.query } },
    }).then(unwrap);
    return { ...pageData, kind } as const;
  }
  const pageData = await client.GET("/api/v1/asset/changes", { params }).then(unwrap);
  return { ...pageData, kind } as const;
}

export type LedgerTreeKind = "location" | "class";

export function getLedgerNode(kind: LedgerTreeKind, id: string) {
  const params = { path: { id } };
  return kind === "location"
    ? client.GET("/api/v1/asset/locations/{id}", { params }).then(unwrap)
    : client.GET("/api/v1/asset/classes/{id}", { params }).then(unwrap);
}

export function listLedgerNodes(kind: LedgerTreeKind, parentId?: string) {
  const params = { query: { parentId } };
  return kind === "location"
    ? client.GET("/api/v1/asset/locations/tree", { params }).then(unwrap)
    : client.GET("/api/v1/asset/classes/tree", { params }).then(unwrap);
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

export function executeChange(id: string, version: number, executedAt: string, reason?: string) {
  return client.POST("/api/v1/asset/changes/{id}/actions/execute", {
    params: { path: { id } }, body: { version, executedAt, ...(reason ? { reason } : {}) },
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
