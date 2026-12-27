import { expect, it } from "vitest";
import { actionsFor, branchLabel, localInstant } from "@/modules/inspection/anomaly";

it("AC-INSP-004 未建草稿和抢修待接不展示为送达或已提交", () => {
  expect(branchLabel({ targetType: "WO", request: "DRAFT", stage: "PENDING_CONNECTION" })).toContain("待接");
  expect(branchLabel({ targetType: "WO", request: "EMERGENCY", stage: "PENDING_CONNECTION" })).not.toContain("已提交");
  expect(branchLabel({ targetType: "HAZARD", request: "URGENT", stage: "PENDING_CONNECTION" })).toContain("隐患");
});

it("AC-INSP-011 处置只显示服务器给出的动作，工厂时区保留", () => {
  expect(actionsFor([])).toEqual([]);
  expect(actionsFor(["observe", "unknown"])).toEqual(["observe"]);
  expect(localInstant("2026-12-27T08:30")).toBe("2026-12-27T08:30:00+08:00");
});
