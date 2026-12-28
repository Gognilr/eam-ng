import type { components } from "@/api/generated/schema";
import { unsealTargets } from "./presentation";

type S = components["schemas"];
type Form = {
  type: string;
  reason: string;
  date?: string;
  status?: string;
  target?: string;
  owner?: string;
};

// Q-581、Q-582 只组装本次申请的输入。原状态、属地和审批规则均由服务端冻结。
export function changeRequest(
  original: S["EquipmentArchiveRef"], fresh: S["EquipmentArchiveRef"], form: Form, position?: S["LocationRef"],
): S["EquipmentChangeCreateRequest"] {
  if (!original.id || original.version == null || !original.equipCode
    || original.id !== fresh.id || original.version !== fresh.version || original.equipCode !== fresh.equipCode
    || original.locationId !== fresh.locationId || original.ownerOrgId !== fresh.ownerOrgId || original.useStatus !== fresh.useStatus) {
    throw new Error("原档案已变化，请刷新后重新核对。");
  }
  if (!form.reason.trim()) throw new Error("请填写变动原因。");
  const body = { equipmentId: original.id, changeType: form.type, reason: form.reason.trim(),
    ...(form.date ? { plannedAt: form.date } : {}) };
  if (form.type === "SEAL") return body;
  if (form.type === "UNSEAL") {
    if (!unsealTargets.some(value => value === form.status)) throw new Error("请选择启封后的使用状态。");
    return { ...body, statusAfter: form.status };
  }
  if (form.type === "REMOVE") {
    if (!fresh.locationId) throw new Error("请核对原安装。");
    return form.owner ? { ...body, toOwnerOrgId: form.owner } : body;
  }
  if (form.type === "TRANSFER" && !fresh.locationId && !form.target && form.owner && form.owner !== fresh.ownerOrgId)
    return { ...body, toOwnerOrgId: form.owner };
  if (form.type !== "TRANSFER" && (form.type !== "INSTALL" || fresh.locationId)) throw new Error("请核对原安装与申请类型。");
  if (!position?.id || form.target !== position.id || fresh.locationId === position.id || !position.effectiveOwnerOrgId
    || !position.tagNo || !["TAG", "SUB_TAG"].includes(position.nodeType ?? "") || position.status !== "ACTIVE")
    throw new Error("请从位置树选择有效的目标位号。");
  return { ...body, toLocationId: position.id };
}
