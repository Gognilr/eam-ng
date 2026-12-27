import { describe, expect, it } from "vitest";
import { describeDifference, propagationRequest } from "@/modules/inspection/standard-input";

describe("AC-INSP-014 · 下发预览与确认", () => {
  const standard = { classId: "class-a", itemId: "item-a", version: 3 };
  const preview = {
    previewId: "preview-a",
    affected: 1,
    standard: { parentId: "class-a", id: "item-a", version: 3 },
    equipment: [{ difference: "CHANGED" as const }, { difference: "CUSTOMIZED" as const }],
  };

  it("只确认当前版本的原预览，设备定制项随原回执展示", () => {
    expect(propagationRequest(standard, preview)).toEqual({ ...standard, previewId: "preview-a" });
    expect(preview.equipment.map((row) => describeDifference(row.difference))).toEqual([
      "继承项待更新",
      "已定制，保留",
    ]);
    expect(() => propagationRequest({ ...standard, version: 4 }, preview)).toThrow("重新预览");
    expect(() => propagationRequest({ ...standard, classId: "class-b" }, preview)).toThrow(
      "重新预览",
    );
    expect(() => propagationRequest(standard, { ...preview, affected: 0 })).toThrow("重新预览");
  });
});
