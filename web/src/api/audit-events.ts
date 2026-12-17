import { client } from "./client";

// hardcode-ok: 审计只读列表的分页尺寸与现行 GET 默认一致，不是审计策略。
export const auditEventPageSize = 20;
const categories = new Set(["PERMISSION", "CONFIG", "BUSINESS", "PII_VIEW", "EXPORT", "INTEGRATION", "SYSTEM"]);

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
    const action = moduleCode && row?.action?.startsWith(moduleCode + ".")
      && /^[a-zA-Z][a-zA-Z0-9_.-]{1,63}$/.test(row.action) ? row.action : "";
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
