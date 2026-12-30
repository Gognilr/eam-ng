import { rawRequest } from "@/api/client";
import type { components } from "@/api/generated/schema";

export type Model = components["schemas"];
export const labels: Record<string, string> = {
  HOT: "动火", SPACE: "受限空间", OPEN: "管线与设备打开", HEIGHT: "高处", LIFT: "吊装",
  TEMP: "临时用电", DIG: "动土", ROAD: "断路", OTHER: "非常规检修",
  INSERT: "堵盲板", REMOVE: "抽盲板", NORMAL: "一般", EXTENDED: "特殊", SPECIAL: "特级",
  L1: "一级", L2: "二级", L3: "三级", L4: "四级",
  POWER: "停送电", WORK: "电气工作票", SWITCH: "倒闸操作票", INTERLOCK: "联锁摘除", VALVE: "阀门强制",
  DRAFT: "待申请", PREPARE: "准备", SIGNING: "签批中", ISSUED: "已签发", ACTIVE: "当班作业",
  PAUSED: "已暂停", UNFINISHED: "未完交回", RETURNING: "清场待验", ACCEPTED: "待关票", CLOSED: "已办结",
  EXPIRED: "超期停工", CANCELLED: "已取消", RETURNED: "已退回", BACKUP: "备用核实中",
  EXCEPTION: "异常待核", PROCESSING: "办理中", IN_FORCE: "已执行", RESTORING: "恢复中", INTERRUPTED: "已中断",
  INTERNAL: "综合许可", EXTERNAL: "外部原票", EXEMPT: "免办核定", PASS: "确认", FAIL: "未通过",
  LEADER: "作业负责人", GUARD: "监护人", WORKER: "作业人员", TESTER: "检测人", WELDER: "动火人",
  DRIVER: "起重司机", SIGNAL: "指挥", ELECTRICIAN: "电工", CLIMBER: "登高作业人员",
  commit: "施工承诺", owner: "属地签发", safety: "安全审批", special: "特级确认",
  issue: "签发", handover: "交接", leader: "交底", supervisor: "带班交底", brief: "本人签认",
  start: "开工", resume: "复工", guard: "监护", stop: "叫停", patrol: "巡查", gas: "检测",
  "gas-watch": "核对检测", "gas-review": "复查检测", clear: "清场", accept: "验收", close: "关票",
  cancel: "取消", authorize: "解除授权", release: "实际解除", "review-release": "解除复核", released: "解除完毕",
  measure: "措施落实", "review-measure": "措施复核", lock: "上锁挂牌", verify: "验证", unlock: "摘锁",
  "personal-lock": "挂个人锁", request: "申请", impact: "生产影响", approve: "专业批准", disconnect: "停电",
  test: "验电", tag: "上锁挂牌", confirm: "申请人核实", "restore-request": "申请恢复",
  "restore-impact": "复核范围", "restore-approve": "批准恢复", energize: "送电", receipt: "结案回执",
  execute: "执行", bypass: "摘除", restore: "恢复", command: "发令", watch: "监护", permit: "许可", end: "终结",
  "energy-stop": "专业单据异常叫停", timeout: "时限或在岗超时", recheck: "复工复核", "change-member": "换人交接",
  trial: "试车授权", "trial-result": "试车实绩", backup: "备用办理", external: "原票核实", exempt: "免办核准",
  "external-close": "外部办结", reconcile: "逐票对账", apply: "属地申请", jha: "现场危害分析", submit: "提交签发",
  "audit-plan": "专业审核", "approve-plan": "属地批准", plan: "编制隔离方案", "blind-owner": "属地验收盲板",
  "blind-party": "施工方验收盲板", "tool-in": "工具带入", "tool-out": "工具带出", enter: "人员进入",
  exit: "人员离开", inspect: "机具查验", allow: "准用", unfinished: "未完交回", return: "退回重办",
  interrupt: "中断", extend: "工作票延期", executive: "负责人批准", process: "工艺会签", instrument: "仪表会签",
};
export const label = (key?: string) => key ? labels[key] ?? key : "—";
export const stamp = (s?: string) => s ? new Date(s).toLocaleString("zh-CN", {
  timeZone: "Asia/Shanghai", hour12: false, month: "2-digit", day: "2-digit", hour: "2-digit", minute: "2-digit",
}) : "—";
export function get<T>(path: string) {
  return rawRequest<T>("/api/v1/" + path, { method: "GET", cache: "no-store" });
}
export function post<T>(path: string, body: unknown) {
  return rawRequest<T>("/api/v1/" + path, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) });
}
export function operation() {
  let previous = "", op = "";
  return (input: unknown) => {
    const text = JSON.stringify(input);
    if (previous !== text) { previous = text; op = crypto.randomUUID(); }
    return op;
  };
}
export const localTime = (value?: string) => value ? new Date(value + ":00+08:00").toISOString() : undefined;
