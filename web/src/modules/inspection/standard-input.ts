import type { InspectionSchema as S } from "@/api/inspection";

import { differences } from "./labels";

export function describeDifference(difference: S["ItemDifference"]["difference"]): string {
  return difference ? differences[difference] : "差异暂不可用";
}

export function propagationRequest(
  selection: S["StandardSelection"],
  preview: S["PropagationPreview"],
): S["PropagateRequest"] {
  const standard = preview.standard;
  if (
    !preview.previewId ||
    !preview.affected ||
    standard?.id !== selection.itemId ||
    standard.parentId !== selection.classId ||
    standard.version !== selection.version
  ) {
    throw new Error("请重新预览有变更的继承项。");
  }
  return { ...selection, previewId: preview.previewId };
}

export function checkError(item: S["CheckDefinition"]): string {
  if (!item.code.trim() || !item.name.trim() || !item.applicableStates.length)
    return "请填写编码、名称并选择适用状态。";
  if (
    item.points.some((point) => !point.code.trim() || !point.name.trim()) ||
    new Set(item.points.map((point) => point.code.trim())).size !== item.points.length
  ) {
    return "测点须填写编码和名称，编码在本检查项内唯一。";
  }
  if (item.itemType === "MEASURE") {
    if (!item.unitCode) return "请选择计量单位。";
    const limits = [item.alarmLow, item.warnLow, item.warnHigh, item.alarmHigh].filter(
      (value): value is number => value !== undefined,
    );
    if (limits.some((value, index) => index > 0 && value < (limits[index - 1] ?? value))) {
      return "限值须按报警下限、预警下限、预警上限、报警上限递增。";
    }
  }
  if (item.itemType === "COUNT" && !item.countLevel) return "请选择计数异常等级。";
  return "";
}
