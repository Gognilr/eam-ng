import { client } from "./client";

const isModuleCode = (code: unknown): code is string =>
  typeof code === "string" && /^[a-zA-Z][a-zA-Z0-9_-]{0,63}$/.test(code);

export async function getModuleStates(signal: AbortSignal) {
  const result = await client.GET("/api/v1/feature/modules", { signal, cache: "no-store" });
  if (!result.response.ok || !Array.isArray(result.data)) {
    throw new Error("模块状态未能确认。");
  }
  const seen = new Set<string>();
  return result.data.map((row) => {
    if (!isModuleCode(row?.code) || seen.has(row.code) || typeof row.enabled !== "boolean"
      || typeof row.toggleable !== "boolean") {
      throw new Error("模块状态未能确认。");
    }
    seen.add(row.code);
    const changedAt = typeof row.changedAt === "string" ? Date.parse(row.changedAt) : NaN;
    return {
      code: row.code,
      name: typeof row.name === "string" && row.name.trim() ? row.name : row.code,
      parentCode: isModuleCode(row.parentCode) ? row.parentCode : undefined,
      enabled: row.enabled,
      toggleable: row.toggleable,
      changedAt: Number.isFinite(changedAt) ? new Date(changedAt).toISOString() : undefined,
    };
  });
}
