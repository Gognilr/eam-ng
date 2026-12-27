import { client, unwrap } from "./client";
import type { components, paths } from "./generated/schema";

export type AssetLabelRequest = components["schemas"]["AssetLabelRequest"];
export function createAssetLabels(body: AssetLabelRequest, signal: AbortSignal) {
  return client.POST("/api/v1/asset/labels", { body, signal }).then(unwrap);
}

export type AssetListKind = "equipment" | "change";
export const assetPageSize = 20;

export function getEquipment(id: string, signal?: AbortSignal) {
  return client.GET("/api/v1/asset/equipments/{id}", { params: { path: { id } }, signal }).then(unwrap);
}

export function getEquipmentParameters(id: string, signal: AbortSignal) {
  return client.GET("/api/v1/asset/equipments/{id}/parameters", {
    params: { path: { id } }, signal, cache: "no-store",
  }).then(unwrap);
}

export type ArchiveReference = "classId" | "modelId" | "manufacturerId";

// W03 只保留已核对的名称和停用标记，不缓存目录联系人、模板参数或动作。
export async function getArchiveReference(
  field: ArchiveReference, id: string, equipment: components["schemas"]["EquipmentArchiveRef"], signal: AbortSignal,
) {
  const request = { params: { path: { id } }, signal, cache: "no-store" } as const;
  if (field === "classId") {
    const row = await client.GET("/api/v1/asset/classes/{id}", request).then(unwrap);
    if (row.id !== id || row.domainCode !== equipment.domainCode || row.specialtyCode !== equipment.specialtyCode) return null;
    return { name: row.name, enabled: row.enabled };
  }
  if (field === "modelId") {
    const row = await client.GET("/api/v1/asset/models/{id}", request).then(unwrap);
    if (row.id !== id || row.classId !== equipment.classId
      || (equipment.manufacturerId != null && row.manufacturerId !== equipment.manufacturerId)) return null;
    return { name: row.modelNo, enabled: row.enabled };
  }
  const row = await client.GET("/api/v1/asset/manufacturers/{id}", request).then(unwrap);
  return row.id === id ? { name: row.name, enabled: row.enabled } : null;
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

export async function listAssets(kind: AssetListKind, page: number, filters: LedgerFilters = {}, signal?: AbortSignal) {
  const params = { query: { page, size: assetPageSize } };
  if (kind === "equipment") {
    const pageData = await client.GET("/api/v1/asset/equipments/ledger", {
      params: { query: { ...filters, ...params.query } }, signal, cache: "no-store",
    }).then(unwrap);
    return { ...pageData, kind } as const;
  }
  const pageData = await client.GET("/api/v1/asset/changes", { params }).then(unwrap);
  return { ...pageData, kind } as const;
}

// B01 §8。只有已校验的数值条件使用原始 JSON 数字，其他文本仍由 JSON.stringify 转义。
export function searchLedger(
  body: components["schemas"]["EquipmentLedgerSearch"], numericFacts: Set<string>, signal: AbortSignal,
) {
  function exact(text: string): unknown {
    if (!("rawJSON" in JSON) || typeof JSON.rawJSON !== "function")
      throw new Error("浏览器无法准确提交数值，请使用新版浏览器。");
    return JSON.rawJSON(text);
  }
  return client.POST("/api/v1/asset/equipments/ledger/search", {
    body, signal, cache: "no-store",
    bodySerializer: (data) => JSON.stringify(data, function (this: { fact?: string }, key, value: unknown) {
      if (key !== "value" || !this.fact || !numericFacts.has(this.fact)) return value;
      return Array.isArray(value) ? value.map(exact) : exact(String(value));
    }),
  }).then(unwrap);
}

export type LedgerTreeKind = "location" | "class";

export function getLedgerNode(kind: LedgerTreeKind, id: string, signal?: AbortSignal) {
  const params = { path: { id } };
  return kind === "location"
    ? client.GET("/api/v1/asset/locations/{id}", { params, signal, cache: "no-store" }).then(unwrap)
    : client.GET("/api/v1/asset/classes/{id}", { params, signal, cache: "no-store" }).then(unwrap);
}

export function listLedgerNodes(kind: LedgerTreeKind, parentId?: string, signal?: AbortSignal) {
  const params = { query: { parentId } };
  return kind === "location"
    ? client.GET("/api/v1/asset/locations/tree", { params, signal, cache: "no-store" }).then(unwrap)
    : client.GET("/api/v1/asset/classes/tree", { params, signal, cache: "no-store" }).then(unwrap);
}

export function getPositionGroup(id: string, signal: AbortSignal) {
  return client.GET("/api/v1/asset/position-groups/{id}", {
    params: { path: { id } }, signal, cache: "no-store",
  }).then(unwrap);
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
