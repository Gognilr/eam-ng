import { describe, expect, it } from "vitest";
import { planWrite, unitPlanAction } from "@/modules/inspection/plan-input";
import type { components } from "@/api/generated/schema";

type Definition = components["schemas"]["PlanDefinition"];
const definition: Definition = {
  code: "P-1",
  name: "示例巡检",
  targetKind: "ROUTE",
  targetId: "route-a",
  targetVersion: 4,
  layer: "PATROL",
  ownerOrgId: "owner-a",
  unitId: "unit-a",
  execOrgId: "team-a",
  frequency: { kind: "EVERY_N_HOURS", anchor: "08:00", hours: 2 },
  windowMinutes: 30,
  validFrom: "2026-12-27",
  enabled: true,
  nfcRequired: true,
};

describe("AC-INSP-001 · 排程与已有任务的处理", () => {
  it("修改必须明确保留或重排，并绑定服务端读取的版本和窗口配置", () => {
    expect(() => planWrite(definition, 7, undefined)).toThrow("保留或重排");
    expect(planWrite(definition, 7, "KEEP")).toMatchObject({
      version: 7,
      pending: "KEEP",
      definition: { windowMinutes: 30, frequency: { hours: 2, anchor: "08:00" } },
    });
    expect(planWrite(definition, 7, "REGENERATE").pending).toBe("REGENERATE");
    expect(planWrite(definition, undefined, undefined).pending).toBeUndefined();
  });

  it("装置批量动作绑定完整计划版本，任何一条缺少服务端动作即停止", () => {
    const first = { id: "plan-a", version: 3, definition, availableActions: ["pause-by-unit"] };
    const second = { id: "plan-b", version: 5, definition, availableActions: [] };
    expect(() => unitPlanAction("unit-a", [first, second], "pause-by-unit", "检修")).toThrow();
    expect(
      unitPlanAction(
        "unit-a",
        [first, { ...second, availableActions: first.availableActions }],
        "pause-by-unit",
        "检修",
      ),
    ).toEqual({
      unitId: "unit-a",
      reason: "检修",
      plans: [
        { id: "plan-a", version: 3 },
        { id: "plan-b", version: 5 },
      ],
    });
  });
});
