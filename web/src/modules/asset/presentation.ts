import { computed, type Ref } from "vue";
import type { AssetListKind } from "@/api/asset";
import { useAuthStore } from "@/app/stores/auth";
import { flattenMenuTree } from "@/app/router";

export const assetLists = {
  equipment: { title: "设备台账", path: "/asset/equipments", permission: "asset:equipment:view" },
  change: { title: "变动申请", path: "/asset/changes", permission: "asset:change:view" },
} as const;

export function useAssetAccess(kind: AssetListKind | Ref<AssetListKind>) {
  const auth = useAuthStore();
  return computed(() => {
    const entry = assetLists[typeof kind === "string" ? kind : kind.value];
    return auth.can(entry.permission)
      && flattenMenuTree(auth.user?.menus).some((menu) => menu.routePath === entry.path);
  });
}

// B01 §3.2、§4：只翻译协议中的状态与变动类型，不用于推断办理动作。
export const changeTypes = new Map([
  ["TRANSFER", "调拨"], ["REMOVE", "拆下入库"], ["INSTALL", "安装"],
  ["SEAL", "封存"], ["UNSEAL", "启封"], ["SCRAP", "报废"],
]);
export type ChangeAction = "submit" | "cancel" | "execute";
export const actionLabels = { submit: "提交", cancel: "撤销", execute: "执行报废" } as const;
export const changeStates = new Map([
  ["DRAFT", "草稿"], ["PENDING_APPROVAL", "审批中"], ["APPROVED", "已批准，待执行"],
  ["DONE", "已执行"], ["REJECTED", "已驳回"], ["CANCELLED", "已撤销"],
]);
export const useStates = new Map([
  ["RUNNING", "运行"], ["STANDBY", "备用"], ["UNDER_REPAIR", "检修中"],
  ["OUTSOURCED", "外修中"], ["IDLE", "停用"], ["SEALED", "封存"],
  ["PENDING_SCRAP", "待报废"], ["SCRAPPED", "已报废"],
]);
// Q-581：只约束启封目标参数，不从设备当前状态推导操作权限。
export const unsealTargets = ["RUNNING", "STANDBY", "UNDER_REPAIR", "OUTSOURCED", "IDLE"] as const;

export function sealTarget(type?: string, after?: string) {
  if (type === "SEAL") return "SEALED";
  if (type === "UNSEAL" && unsealTargets.some((target) => target === after)) return after;
}

export function changeActionLabel(action: ChangeAction, type?: string) {
  return action === "execute" && (type === "SEAL" || type === "UNSEAL")
    ? "执行" + describeCode(changeTypes, type) : actionLabels[action];
}

export const techStates = new Map([
  ["GOOD", "完好"], ["DEFECTIVE", "带缺陷运行"], ["BAD", "不完好"],
]);

export function describeCode(labels: ReadonlyMap<string, string>, code?: string) {
  return code ? labels.get(code) ?? code : "未提供";
}

// 报废会保留旧位号，但解除当前位置：不可仅凭旧 tagNo 宣称仍在该位。
export function currentTag(equipment: { tagNo?: string; locationId?: string }) {
  return equipment.locationId ? equipment.tagNo?.trim() || "未提供位号" : "未安装";
}
