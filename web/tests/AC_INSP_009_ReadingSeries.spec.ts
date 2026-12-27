import { expect, it } from "vitest";
import type { InspectionSchema as Schema } from "@/api/inspection";
import { factoryDayRange, requireMatchingHistory } from "@/modules/inspection/execution-facts";
import { comparableRuns, previousMeasure } from "@/modules/inspection/reading-series";

const reading = {
  taskId: "original",
  equipmentId: "machine",
  checkItemId: "check",
  itemCode: "VIB",
  itemType: "MEASURE",
  pointCode: "RADIAL",
  recordAt: "2026-12-27T08:00:00+08:00",
} as const;
const item = {
  id: "check",
  version: 4,
  item: {
    name: "振动",
    code: "VIB",
    itemType: "MEASURE",
    unitCode: "mm/s",
    layer: "PATROL",
    sort: 1,
    enabled: true,
    photoRule: "NEVER",
    phenomena: [],
    applicableStates: ["RUNNING"],
    points: [{ code: "RADIAL", name: "径向" }],
  },
} satisfies Schema["CheckItem"];
const snapshot = { checks: [{ equipmentId: reading.equipmentId, items: [item] }] };
const sample = (hour: string, overrides: Schema["MeasureSeriesPoint"] = {}) => ({
  taskId: reading.taskId,
  checkItemId: reading.checkItemId,
  pointCode: reading.pointCode,
  recordAt: "2026-12-27T" + hour + ":00+08:00",
  value: 0,
  timeSuspect: false,
  ...overrides,
});

it("AC-INSP-009 时钟存疑、其他原任务、未知版本和单位均不得连线，前次可见的零值保留", () => {
  const rows = [
    sample("07:50"),
    sample("07:51"),
    sample("07:52", { timeSuspect: true }),
    sample("07:53"),
    sample("07:54", { taskId: "another" }),
    sample("07:55"),
    sample("07:56", { pointCode: "AXIAL", value: 8 }),
    sample("08:00", { value: 9 }),
  ];
  expect(comparableRuns(rows, reading, snapshot).map((run) => run.length)).toEqual([2, 1, 1, 1]);
  expect(comparableRuns(rows, reading, undefined)).toEqual([]);
  expect(
    comparableRuns(rows, reading, {
      checks: [
        {
          equipmentId: reading.equipmentId,
          items: [{ ...item, item: { ...item.item, unitCode: undefined } }],
        },
      ],
    }),
  ).toEqual([]);
  expect(previousMeasure(rows, reading)).toEqual(rows[5]);
});

it("AC-INSP-007 统计划定厂区日界，返回另外任务或版本改变时拒绝拼接历史", () => {
  expect(factoryDayRange("2026-12-31", "2026-12-31")).toEqual({
    from: "2026-12-31T00:00:00+08:00",
    to: "2027-01-01T00:00:00+08:00",
  });
  expect(factoryDayRange("2026-02-30", "2026-03-01")).toBeUndefined();
  expect(() => requireMatchingHistory("original", 3, { taskId: "another", version: 3 })).toThrow(
    "不可查看",
  );
  expect(() => requireMatchingHistory("original", 3, { taskId: "original", version: 4 })).toThrow(
    "版本不一致",
  );
});
