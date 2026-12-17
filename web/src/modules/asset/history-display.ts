import type { components } from "@/api/generated/schema";
import { isAssetId } from "./use-ledger-filters";
import { changeTypes, techStates, useStates } from "./presentation";

type EquipmentEvent = components["schemas"]["EquipmentEventRef"];
export type Installation = components["schemas"]["EquipmentInstallationSummary"];

// 只接受单个规范 UUID；重复参数和夹带的路径、查询串不能成为站内链接。
export function assetUuid(input: unknown): string | undefined {
  return isAssetId(input) ? input.toLowerCase() : undefined;
}

export function belongsTo(row: Installation, equipmentId: string) {
  return isAssetId(row.id) && row.equipmentId === equipmentId
    && isAssetId(row.locationId) && !!row.installedAt;
}

export function installationState(row: Installation, currentLocationId?: string) {
  if (row.removedAt) return "历史安装";
  return row.locationId && row.locationId === currentLocationId ? "当前安装" : "未登记拆下时间";
}

// B01 §3.4：同一张申请可同时产生拆下、报废和状态变更，标题不能代替事件类型。
export const eventLabels: ReadonlyMap<string, string> = new Map<string, string>([
  ...changeTypes, ["REMOVE", "拆下"], ["USE_STATUS", "使用状态变更"], ["TECH_STATUS", "技术状况变更"],
  ["REPAIR", "维修"], ["PART_REPLACE", "部件更换"], ["PM", "预防性维护"], ["INSPECTION", "检验"],
  ["MODIFICATION", "技改"], ["OUTSOURCE_OUT", "外修出厂"], ["OUTSOURCE_BACK", "外修返厂"], ["CUSTOM", "专属履历"],
]);

export function eventLabel(event: EquipmentEvent) {
  return eventLabels.get(event.eventType ?? "") ?? "履历记录";
}

export function statusChange(event: EquipmentEvent) {
  const labels = event.eventType === "USE_STATUS" ? useStates
    : event.eventType === "TECH_STATUS" ? techStates : undefined;
  const before = event.attrs?.oldStatus;
  const after = event.attrs?.newStatus;
  if (!labels || typeof before !== "string" || typeof after !== "string") return;
  const from = labels.get(before);
  const to = labels.get(after);
  return from && to ? from + " → " + to : undefined;
}
