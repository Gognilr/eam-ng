import type { components } from "@/api/generated/schema";

type ActionInfo = components["schemas"]["ActionInfo"];

export function hasAvailableAction(
  actions: readonly ActionInfo[] | undefined,
  code: string,
): boolean {
  return actions?.some((action) => action.code === code) ?? false;
}
