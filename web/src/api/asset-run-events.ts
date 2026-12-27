import { assetPageSize, getEquipment } from "./asset";
import { client, unwrap } from "./client";
import type { components } from "./generated/schema";

export type RunEvent = components["schemas"]["RunEventView"];
export type RunEventCreate = components["schemas"]["RunEventCreate"];
export type RunEventVoid = components["schemas"]["RunEventVoidParams"];
export type RuntimePeriod = { from: string; to: string };

export async function readRunEventPage(equipmentId: string, period: RuntimePeriod, page: number, signal: AbortSignal) {
  const equipment = await getEquipment(equipmentId, signal);
  if (equipment.id !== equipmentId || !Number.isSafeInteger(equipment.version)) {
    throw new Error("未取得匹配的实物档案。");
  }
  const [runtime, events] = await Promise.all([
    client.GET("/api/v1/asset/runtime", {
      params: { query: { equipmentId, ...period } }, signal, cache: "no-store",
    }).then(unwrap),
    client.GET("/api/v1/asset/run-events", {
      params: { query: { equipmentId, page, size: assetPageSize } }, signal, cache: "no-store",
    }).then(unwrap),
  ]);
  if (runtime.equipmentId !== equipmentId || Date.parse(runtime.from) !== Date.parse(period.from)
    || Date.parse(runtime.to) !== Date.parse(period.to) || events.page !== page || events.size !== assetPageSize
    || !Array.isArray(runtime.days) || !Array.isArray(runtime.months) || !Array.isArray(runtime.availableActions)
    || !Number.isFinite(runtime.runHours) || !Number.isFinite(runtime.cumulativeHours)
    || events.total == null || !Number.isSafeInteger(events.total) || !Array.isArray(events.items)
    || events.items.some((row) => row.equipmentId !== equipmentId)) {
    throw new Error("运行记录回执与所选实物、区间或页码不一致，请重新读取。");
  }
  if (runtime.equipmentVersion !== equipment.version
    || events.items.some((row) => row.equipmentVersion !== runtime.equipmentVersion)) {
    throw new Error("读取期间实物记录已更新，请重新读取。");
  }
  return { equipment, runtime, items: events.items, total: events.total };
}

export type RunEventPage = Awaited<ReturnType<typeof readRunEventPage>>;

export function recordRunEvent(body: RunEventCreate, key: string, signal: AbortSignal) {
  return client.POST("/api/v1/asset/run-events", {
    body, params: { header: { "Idempotency-Key": key } }, signal,
  }).then(unwrap);
}

export function voidRunEvent(id: string, body: RunEventVoid, key: string, signal: AbortSignal) {
  return client.POST("/api/v1/asset/run-events/{id}/actions/void", {
    body, params: { path: { id }, header: { "Idempotency-Key": key } }, signal,
  }).then(unwrap);
}
