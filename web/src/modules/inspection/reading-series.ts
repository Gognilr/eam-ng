import type { InspectionSchema as Schema } from "@/api/inspection";
import { frozenItem } from "./execution-facts";

type Point = Schema["MeasureSeriesPoint"];
type Reading = Schema["InspectionReading"];

export function samePoint(first?: string, second?: string) {
  return (first ?? null) === (second ?? null);
}

export function sharesFrozenMeasure(
  point: Point,
  reading: Reading,
  snapshot: Schema["TaskSnapshot"] | undefined,
) {
  if (
    !reading.taskId ||
    point.taskId !== reading.taskId ||
    !reading.checkItemId ||
    point.checkItemId !== reading.checkItemId ||
    !samePoint(point.pointCode, reading.pointCode)
  )
    return false;
  const item = frozenItem(snapshot, reading);
  if (item?.version === undefined || item.item?.itemType !== "MEASURE" || !item.item.unitCode)
    return false;
  const points = item.item.points;
  return reading.pointCode
    ? !!points?.some((candidate) => candidate.code === reading.pointCode)
    : points?.length === 0;
}

export function previousMeasure(points: Point[], reading: Reading) {
  const anchor = Date.parse(reading.recordAt ?? "");
  // 序列按现场时间正序返回。保守排除同一可分辨时刻的点。
  return points
    .slice()
    .reverse()
    .find(
      (point) =>
        samePoint(point.pointCode, reading.pointCode) &&
        Date.parse(point.recordAt ?? "") < anchor &&
        typeof point.value === "number" &&
        Number.isFinite(point.value),
    );
}

type Sample = { time: number; value: number };

export function comparableRuns(
  points: Point[],
  reading: Reading,
  snapshot: Schema["TaskSnapshot"] | undefined,
) {
  const runs: Sample[][] = [];
  let run: Sample[] = [];
  for (const point of points) {
    const time = Date.parse(point.recordAt ?? "");
    const value = point.value;
    const previous = run[run.length - 1];
    if (
      point.timeSuspect !== false ||
      !sharesFrozenMeasure(point, reading, snapshot) ||
      value === undefined ||
      !Number.isFinite(value) ||
      !Number.isFinite(time) ||
      (previous && time <= previous.time)
    ) {
      run = [];
      continue;
    }
    if (!run.length) runs.push(run);
    run.push({ time, value });
  }
  return runs;
}
