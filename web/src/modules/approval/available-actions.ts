import type { ApprovalTask } from "@/api/approval";

export const approvalTaskActions = ["APPROVE", "REJECT", "RETURN", "TRANSFER", "ADD_SIGN"] as const;
export type TaskAction = (typeof approvalTaskActions)[number];

export function availableTaskActions(task: ApprovalTask): TaskAction[] {
  const available = new Set(task.availableActions ?? []);
  return approvalTaskActions.filter((action) => available.has(action));
}

export function taskActionLabel(action: TaskAction): string {
  switch (action) {
    case "APPROVE": return "通过";
    case "REJECT": return "驳回";
    case "RETURN": return "退回";
    case "TRANSFER": return "转办";
    case "ADD_SIGN": return "加签";
  }
}
