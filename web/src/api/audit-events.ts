import { client } from "./client";

// hardcode-ok: 审计只读列表的分页尺寸与现行 GET 默认一致，不是审计策略。
export const auditEventPageSize = 20;
const categories = new Set(["PERMISSION", "CONFIG", "BUSINESS", "PII_VIEW", "EXPORT", "INTEGRATION", "SYSTEM", "SECURITY", "OPERATION"]);
// 这些旧动作来自服务端的固定写入，不接受任意不带模块前缀的动作值。
const legacyActions = new Set([
  "asset:equipment.update",
  "feature:MODULE_ENABLE", "feature:MODULE_DISABLE",
  "file:ARCHIVE_JOB_CREATED", "file:VIRUS_SCAN_REJECTED",
  "integration:INTEGRATION_CONFIG_UPDATE", "integration:INTEGRATION_OUTBOX_ABANDON",
  "integration:INTEGRATION_OUTBOX_RETRY", "integration:INTEGRATION_RECONCILIATION_RESOLVE",
  "schedule:SCHEDULE_SET_NEXT_DUE",
]);

export async function getAuditEvents(page: number, signal: AbortSignal) {
  const result = await client.GET("/api/v1/audit/logs", {
    params: { query: { filter: {}, page, size: auditEventPageSize } },
    signal,
    cache: "no-store",
  });
  const value = result.data;
  const total = value?.total;
  if (!result.response.ok || value?.page !== page || value.size !== auditEventPageSize
    || typeof total !== "number" || !Number.isSafeInteger(total) || total < 0
    || !Array.isArray(value.items) || value.items.length > auditEventPageSize || value.items.length > total) {
    throw new Error("未能读取当前审计事件。");
  }
  // 只缓存界面所需的结构字段；不进入缓存的原 API 字段不传给组件。
  const items = value.items.map((row) => {
    const moduleCode = row?.moduleCode && /^[a-zA-Z][a-zA-Z0-9_-]{0,31}$/.test(row.moduleCode) ? row.moduleCode : "";
    const action = moduleCode && typeof row?.action === "string"
      && /^[a-zA-Z][a-zA-Z0-9_.-]{1,63}$/.test(row.action)
      && (row.action.startsWith(moduleCode + ".") || legacyActions.has(`${moduleCode}:${row.action}`)) ? row.action : "";
    const at = typeof row?.loggedAt === "string" ? Date.parse(row.loggedAt) : NaN;
    return {
      at: Number.isFinite(at) ? new Date(at).toISOString() : undefined,
      moduleCode,
      action,
      category: row?.category && categories.has(row.category) ? row.category : "",
    };
  });
  return { items, page, total };
}
