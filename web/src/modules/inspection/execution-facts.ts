import type { InspectionSchema as Schema } from "@/api/inspection";
import { ApiError, httpStatus } from "@/api/problem";
import { formatDateTime } from "@/utils/date-time";
import { taskStates } from "./labels";
import { equipmentLabel } from "./references";

export const unconfirmed = "未确认";

const pointStatuses: Record<string, string> = {
  PENDING: "待打卡",
  DONE: "已打卡",
  NFC_ABNORMAL: "标签异常",
  MISSED: "漏点",
};
const timingLabels: Record<string, string> = {
  ON_TIME: "按时",
  DELAYED_UPLOAD: "迟到同步",
  LATE: "现场超时",
  SUSPECT: "时钟存疑",
};
const actionLabels: Record<string, string> = {
  "insp.task.start": "开始任务",
  "insp.point.checkin": "NFC 打卡",
  "insp.nfc.abnormal": "标签异常说明",
  "insp.record.submit": "提交现场记录",
  "insp.task.complete": "现场交单",
};
const readingLevels = { NORMAL: "正常", WARN: "预警", ALARM: "报警", URGENT: "紧急" };

export function pointStatus(status?: string) {
  return pointStatuses[status ?? ""] ?? unconfirmed;
}

export function timingLabel(timing?: string) {
  return timingLabels[timing ?? ""] ?? unconfirmed;
}

export function actionLabel(action?: string) {
  return actionLabels[action ?? ""] ?? "未确认操作";
}

export function levelLabel(level?: Schema["InspectionReading"]["level"]) {
  return level ? (readingLevels[level] ?? unconfirmed) : unconfirmed;
}

export function assessmentLabel(kind?: string) {
  if (kind === "MISSED") return "原判 · 漏检";
  if (kind === "COMPLETED_LATE") return "超时完成";
  if (kind === "COMPLETED") return taskStates.COMPLETED;
  return "判定未确认";
}

export function requireMatchingHistory(
  taskId: string,
  version: number | undefined,
  history: Schema["ExecutionHistory"],
) {
  if (history.taskId !== taskId) {
    throw new ApiError(httpStatus.notFound, { detail: "当前任务的现场记录不可查看。" });
  }
  if (version === undefined || history.version !== version) {
    throw new ApiError(httpStatus.conflict, {
      detail: "任务与现场记录版本不一致，请重新读取原件。",
    });
  }
  return history;
}

type ReadingKey = Pick<
  Schema["InspectionReading"],
  "equipmentId" | "checkItemId" | "itemCode" | "pointCode" | "itemType"
>;

export function frozenItem(snapshot: Schema["TaskSnapshot"] | undefined, row: ReadingKey) {
  if (!row.equipmentId || !row.checkItemId) return;
  return snapshot?.checks
    ?.find((entry) => entry.equipmentId === row.equipmentId)
    ?.items?.find(
      (item) =>
        item.id === row.checkItemId &&
        (!row.itemCode || item.item?.code === row.itemCode) &&
        (!row.itemType || item.item?.itemType === row.itemType),
    );
}

export function pointName(snapshot: Schema["TaskSnapshot"] | undefined, seq?: number) {
  return (
    snapshot?.target?.stops?.find((stop) => stop.seq === seq)?.name ??
    (seq === undefined ? unconfirmed : "顺序 " + seq)
  );
}

export function machineName(snapshot: Schema["TaskSnapshot"] | undefined, id?: string) {
  const machine = snapshot?.target?.stops
    ?.flatMap((stop) => stop.equipment ?? [])
    .find((entry) => id && entry.machine?.equipmentId === id)?.machine;
  return machine ? equipmentLabel(machine) : "设备名称未确认";
}

export function readingName(snapshot: Schema["TaskSnapshot"] | undefined, row: ReadingKey) {
  const definition = frozenItem(snapshot, row)?.item;
  const name = definition?.name ?? row.itemCode ?? "检查项未确认";
  if (!row.pointCode) return name;
  const point = definition?.points?.find((entry) => entry.code === row.pointCode);
  return name + " · " + (point?.name ?? row.pointCode);
}

export function readingUnit(snapshot: Schema["TaskSnapshot"] | undefined, row: ReadingKey) {
  const code = frozenItem(snapshot, row)?.item?.unitCode;
  if (code) return snapshot?.options?.units?.find((unit) => unit.code === code)?.name ?? code;
}

export function readingValue(row: Schema["InspectionReading"]) {
  return (
    row.valueNum ??
    row.valueInt ??
    row.valueText ??
    row.phenomenonCode ??
    (row.observeResult === "NORMAL" ? "正常" : row.observeResult) ??
    unconfirmed
  );
}

export function shiftDay(day: string, offset: number): string | undefined {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(day)) return;
  const date = new Date(day + "T00:00:00Z");
  if (!Number.isFinite(date.getTime()) || date.toISOString().slice(0, 10) !== day) return;
  date.setUTCDate(date.getUTCDate() + offset);
  const shifted = date.toISOString().slice(0, 10);
  return /^\d{4}-\d{2}-\d{2}$/.test(shifted) ? shifted : undefined;
}

export function factoryDayRange(first: string, last: string) {
  const start = shiftDay(first, 0);
  const exclusiveEnd = shiftDay(last, 1);
  if (!start || !exclusiveEnd || start > last) return;
  // 厂区时间采用 Asia/Shanghai（B03 §8.1），服务端区间起含止不含。
  return { from: start + "T00:00:00+08:00", to: exclusiveEnd + "T00:00:00+08:00" };
}

export function readingDays(recordAt?: string) {
  const last = formatDateTime(recordAt, "").slice(0, 10);
  // 12 §7 的近 30 天读数视图，以选中记录的厂区采集日为止日。
  return { first: shiftDay(last, -29) ?? "", last: shiftDay(last, 0) ?? "" };
}
