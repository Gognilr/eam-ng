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
  "continue-evaluation": "按原评估继续维修", "to-project": "转工程立项", "to-backlog": "转入停机待办", evaluate: "专业评估", reject: "评估驳回", dispatch: "派工", reassign: "改派", take: "接单",
  refuse: "拒单", return: "退回草稿", cancel: "撤销", materials: "查机旁物料",
  arrive: "扫码到场", start: "在线开工", log: "工作日志", suspend: "暂停", resume: "在线恢复",
  "prepare-parts": "备料", issue: "实领", use: "装用", handover: "交接", "reverse-use": "装用冲正",
  "return-stock": "实退", "replace-part": "确认换件", "record-side-materials": "完工直接领用",
  "record-side-return": "完工领料退回", qc: "质量记录", "record-completion": "完工证据",
  "publish-rate": "新增单价版本", cost: "记录工时或台班", outsource: "登记外修",
  complete: "彻底修复", "complete-temporary": "临时处理并跟踪", feedback: "属地反馈",
  "sign-accept": "签认本级合格", accept: "本级合格", "accept-fail": "不合格退回",
  APPROVED: "审批通过", RETURNED: "审批退回", REJECTED: "审批驳回", WITHDRAWN: "撤回",
};
export const formatState = (key?: string) => key ? states[key] ?? key : "待核";
export const detailRoute = (id: string) => ({ name: "maint.work-order.detail", params: { id } });
