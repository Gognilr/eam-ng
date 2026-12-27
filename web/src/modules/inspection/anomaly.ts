import type { AnomalyAction, InspectionSchema as Schema } from "@/api/inspection";
import { unconfirmed } from "./execution-facts";

export const statusLabels: Record<string, string> = {
  PENDING: "待处置", OBSERVING: "观察中", HANDLING: "处置中",
  ELIMINATED: "已消除", CLOSED: "已关闭", INVALID: "误报作废",
};
export const sources: Record<string, string> = {
  MANUAL: "手工上报", TREND: "趋势预警", INSPECTION: "巡检发现", CARE: "特护", CARE_JOINT: "联合检查", SPECIAL: "专项检查", URGENT_BUTTON: "紧急上报",
};
export const actionLabels: Record<AnomalyAction, string> = {
  "to-repair": "转报修", "onsite-fixed": "现场已处理", observe: "列入观察",
  "recheck-ok": "复查正常", invalidate: "标为误报",
};
export const historyLabels: Record<string, string> = {
  ...actionLabels, RAISED: "首次发现", FOUND: "再次发现", RECHECK_BAD: "复查仍异常",
  OBSERVE_DUE: "观察到期提醒", OVERDUE: "处置超时升级", LINK_WO: "关联工单", LINK_HAZARD: "关联隐患",
  STATE_WO: "工单反馈", STATE_HAZARD: "隐患反馈",
};

export function actionsFor(raw?: string[]): AnomalyAction[] {
  return (raw ?? []).filter((code): code is AnomalyAction => Object.hasOwn(actionLabels, code));
}

export function branchLabel(branch: Schema["AnomalyBranch"]) {
  const names: Record<string, string> = {
    DRAFT: "报修草稿", TO_REPAIR: "转报修", EMERGENCY: "事故抢修", URGENT: "紧急隐患", SOURCE: "隐患",
  };
  const name = names[branch.request ?? ""] ?? (branch.targetType === "WO" ? "维修" : "隐患");
  if (branch.stage === "SUPERSEDED") return name + " · 原请求已结束";
  if (branch.stage === "SOURCE_DRAFT") return name + " · 已留来源草稿，待核实物、权限和办理条件";
  if (!branch.targetId || branch.stage === "PENDING_CONNECTION") return name + " · 待接，尚无单据回执";
  const labels: Record<string, string> = {
    WO_DRAFT: "草稿待确认，尚未提交", DRAFT: branch.targetType === "HAZARD" ? "初报已存，待补证或分派核实人" : "已退回草稿",
    PENDING_VERIFY: "待核实", PENDING_RECTIFY: "待整改", DUPLICATE: "核实为重复上报",
    PENDING_MAJOR_CONFIRM: "待重大确认", PENDING_TERRITORY: "待属地确认",
    PENDING_EVALUATION: "待评估", PENDING_APPROVAL: "审批中", PENDING_DISPATCH: "待派工",
    PENDING_TAKE: "待接单", PREPARING: "待开工", SUSPENDED: "暂停",
    LINKED: "已关联", CLOSED: branch.targetType === "WO" ? "工单已关闭" : "隐患已销号",
    REJECTED: "已驳回", VOIDED: "已作废", CANCELLED: "已撤销", RECTIFIED: "已整改，待销号",
    NOT_HAZARD: "核实为非隐患", IN_PROGRESS: "执行中", PENDING_ACCEPTANCE: "待验收",
  };
  return [name, branch.targetNo ?? unconfirmed, labels[branch.stage ?? ""] ?? "进度待核对"].join(" · ");
}

export function localInstant(value: string) {
  return value ? value + ":00+08:00" : undefined;
}

export function pointLabel(row: Schema["AnomalySummary"]) {
  return [row.itemName, row.pointCode].filter(Boolean).join(" / ") || row.phenomenonCode || "现场上报";
}
