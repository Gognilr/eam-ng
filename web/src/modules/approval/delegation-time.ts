const beijing = new Intl.DateTimeFormat("en-GB", {
  timeZone: "Asia/Shanghai",
  hourCycle: "h23",
  year: "numeric",
  month: "2-digit",
  day: "2-digit",
  hour: "2-digit",
  minute: "2-digit",
  second: "2-digit",
});
export const delegationTimeFormat = "YYYY-MM-DD HH:mm:ss";

// 平台技术方案 §6 和前端规范 §7：界面使用北京时间，接口收带时区的 ISO 8601。
export function showBeijingDelegationTime(instant?: Date | string): string {
  const date = typeof instant === "string" ? new Date(instant) : instant;
  if (!date || !Number.isFinite(date.getTime())) return "";
  const parts = beijing.formatToParts(date);
  const pick = (name: Intl.DateTimeFormatPartTypes) => parts.find((part) => part.type === name)?.value;
  return `${pick("year")}-${pick("month")}-${pick("day")} ${pick("hour")}:${pick("minute")}:${pick("second")}`;
}

export function delegationTimeForSave(wall: string, original?: string): string | undefined {
  if (!/^\d{4}-\d{2}-\d{2} \d{2}:\d{2}:\d{2}$/.test(wall)) return undefined;
  // 仅改其他字段时保留服务器原瞬间及秒的小数精度，不因日期控件显示粒度改动历史。
  if (original && showBeijingDelegationTime(original) === wall) return original;
  const request = wall.replace(" ", "T") + "+08:00";
  return showBeijingDelegationTime(request) === wall ? request : undefined;
}
