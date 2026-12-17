import type { components } from "@/api/generated/schema";
import { isAssetId } from "./use-ledger-filters";

type Change = components["schemas"]["EquipmentChangeRef"];

// B01 §4 / Q-582：仅展示并核对批准单的固定来源，不在页面上选择设备、位号或属地。
export function installationExecution(record: Change | undefined) {
  if (!record) return;
  const refs = [record.fromLocationId, record.toLocationId, record.fromOwnerOrgId, record.toOwnerOrgId];
  if (refs.some(value => value != null && !isAssetId(value))) return;
  const [from, to, fromOwner, toOwner] = refs;
  const key = JSON.stringify([record.changeType, from, to, fromOwner, toOwner]);
  if (record.changeType === "INSTALL" && !from && to) return { key, label: "执行安装", from, to, toOwner };
  if (record.changeType === "REMOVE" && from && !to) return { key, label: "执行拆下入库", from, to, toOwner };
  if (record.changeType === "TRANSFER" && (to || (!from && toOwner))) {
    return { key, label: "执行调拨", from, to, toOwner };
  }
}
