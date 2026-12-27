import type { components } from "@/api/generated/schema";
export type Schema = components["schemas"];
export const states: Record<string, string> = {
  DRAFT: "草稿", PENDING_TERRITORY: "待属地确认", PENDING_EVALUATION: "待评估",
  PENDING_APPROVAL: "审批中", PENDING_DISPATCH: "待派工", PENDING_TAKE: "待接单",
  PREPARING: "待开工", IN_PROGRESS: "执行中", SUSPENDED: "暂停", PENDING_ACCEPTANCE: "待验收",
  CLOSED: "已关闭", CANCELLED: "已撤销", REJECTED: "已驳回", VOIDED: "已作废", CONVERTED: "已转出",
};
export const labels: Record<string, string> = {
  create: "保存草稿", describe: "修改现象", "confirm-repair": "确认自修及预估费用",
  "confirm-shutdown": "确认停机需求", submit: "正式提交", "territory-confirm": "属地确认",
  evaluate: "专业评估", reject: "评估驳回", dispatch: "派工", reassign: "改派", take: "接单",
  refuse: "拒单", return: "退回草稿", cancel: "撤销", materials: "查机旁物料",
  APPROVED: "审批通过", RETURNED: "审批退回", REJECTED: "审批驳回", WITHDRAWN: "撤回",
};
export const formatState = (key?: string) => key ? states[key] ?? key : "待核";
export const detailRoute = (id: string) => ({ name: "maint.work-order.detail", params: { id } });
