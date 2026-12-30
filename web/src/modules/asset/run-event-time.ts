const localMinuteLength = "YYYY-MM-DDTHH:mm".length;
// 本页面输入标注北京时间（UTC+08:00），接口接收带偏移的时刻。
export function plantTime(input: string): string | undefined {
  if (!/^\d{4}-\d\d-\d\dT\d\d:\d\d(?::\d\d)?$/.test(input)) return;
  const local = input.length === localMinuteLength ? input + ":00" : input;
  const value = local + "+08:00";
  const wallTime = new Date(local + "Z");
  if (!Number.isFinite(wallTime.getTime())) return;
  // 排除 Date.parse 自动进位的无效日期，保留操作员实际输入。
  return wallTime.toISOString().slice(0, 19) === local ? value : undefined;
}
