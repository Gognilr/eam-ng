import type { InspectionSchema } from "@/api/inspection";

export const layers: Record<InspectionSchema["CheckDefinition"]["layer"], string> = {
  PATROL: "岗位巡检",
  SPOT: "专业点检",
  PRECISION: "精密点检",
  CARE: "特护操作记录",
  CARE_JOINT: "特护联合检查",
};
export const itemTypes: Record<InspectionSchema["CheckDefinition"]["itemType"], string> = {
  OBSERVE: "观察",
  MEASURE: "测量",
  COUNT: "计数",
  TEXT: "文本",
  PHOTO: "拍照",
};
export const states: Record<
  InspectionSchema["CheckDefinition"]["applicableStates"][number],
  string
> = {
  RUNNING: "运行",
  STANDBY: "备用",
  UNDER_REPAIR: "检修",
  OUTSOURCED: "外送维修",
  IDLE: "闲置",
  SEALED: "封存",
  PENDING_SCRAP: "待报废",
  SCRAPPED: "已报废",
};
export const levels = { WARN: "预警", ALARM: "报警", URGENT: "紧急" };
export const photoRules: Record<InspectionSchema["CheckDefinition"]["photoRule"], string> = {
  ALWAYS: "总是拍照",
  ON_ABNORMAL: "异常时拍照",
  NEVER: "无需拍照",
};
export const differences: Record<
  NonNullable<InspectionSchema["ItemDifference"]["difference"]>,
  string
> = {
  MISSING: "缺少继承项",
  MANUAL: "单机新增，保留",
  CUSTOMIZED: "已定制，保留",
  CHANGED: "继承项待更新",
  SAME: "已一致",
  OTHER_CLASS: "原子类继承，保留",
};
export const taskStates: Record<NonNullable<InspectionSchema["TaskSummary"]["status"]>, string> = {
  PENDING: "未开始",
  IN_PROGRESS: "进行中",
  COMPLETED: "已完成",
  COMPLETED_LATE: "超时完成",
  MISSED: "漏检",
  CANCELLED: "已撤回",
};
export const frequencies: Record<InspectionSchema["Frequency"]["kind"], string> = {
  EVERY_N_HOURS: "每 N 小时",
  TIMES_OF_DAY: "每天指定时刻",
  PER_SHIFT: "每班",
  DAILY: "每天",
  WEEKLY: "每周",
  MONTHLY: "每月",
  EVENT: "装置事件",
};
export const targetKinds: Record<InspectionSchema["PlanDefinition"]["targetKind"], string> = {
  ROUTE: "路线",
  OBJ_GROUP: "点检对象组",
  SWITCH: "主备位号组",
};
