import type { InspectionSchema as S } from "@/api/inspection";
import { actionsInclude, validVersion } from "./requests";

export type UnitAction = "pause-by-unit" | "resume-by-unit";
export type Pending = NonNullable<S["PlanWrite"]["pending"]>;

export function planWrite(
  definition: S["PlanDefinition"],
  version: number | undefined,
  pending: Pending | undefined,
): S["PlanWrite"] {
  if (version !== undefined && !pending) throw new Error("请选择保留或重排未开始任务。");
  return { definition, version, pending: version === undefined ? undefined : pending };
}

export function unitPlanAction(
  unitId: string,
  plans: S["PlanView"][],
  action: UnitAction,
  reason: string,
): S["UnitPlanAction"] {
  if (!plans.length) throw new Error("未查到该装置的计划。");
  if (action === "pause-by-unit" && !reason.trim()) throw new Error("请填写装置暂停原因。");
  const revisions = plans.map((plan) => {
    if (
      !plan.id ||
      !validVersion(plan.version) ||
      plan.definition?.unitId !== unitId ||
      !actionsInclude(plan, action)
    ) {
      throw new Error("计划范围、版本或可用动作已变化，请重新读取整装置计划。");
    }
    return { id: plan.id, version: plan.version };
  });
  if (new Set(revisions.map((plan) => plan.id)).size !== revisions.length) {
    throw new Error("计划清单已变化，请重新读取。");
  }
  return { unitId, plans: revisions, reason: reason.trim() || undefined };
}
