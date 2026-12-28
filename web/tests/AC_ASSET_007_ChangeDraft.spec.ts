import { describe, expect, it } from "vitest";
import { changeRequest } from "@/modules/asset/change-draft";

describe("AC-ASSET-007 当前实物变动申请", () => {
  const original = { id: "device", version: 4, locationId: "old", equipCode: "EQ0000001", useStatus: "IDLE" };
  const form = { type: "TRANSFER", reason: "调拨", target: "new", owner: "stale", status: "RUNNING" };
  const position = { id: "new", nodeType: "TAG", tagNo: "PIPE-1", status: "ACTIVE", effectiveOwnerOrgId: "org" };
  it("换装、过版、位置失效均须重新选择", () => {
    expect(() => changeRequest(original, { ...original, locationId: "new" }, form, position)).toThrow();
    expect(() => changeRequest(original, { ...original, version: 5 }, form, position)).toThrow();
    expect(() => changeRequest(original, original, form, { ...position, status: "DISABLED" })).toThrow();
  });
  it("调拨不带其他类型的状态和保管单位，封存不借用目标位号", () => {
    expect(changeRequest(original, original, form, position)).toEqual({
      equipmentId: original.id, changeType: "TRANSFER", toLocationId: "new", reason: "调拨",
    });
    expect(changeRequest(original, original, { ...form, type: "SEAL" })).toEqual({
      equipmentId: original.id, changeType: "SEAL", reason: "调拨",
    });
  });
});
