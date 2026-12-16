import type { ApprovalTask } from "@/api/approval";
import type { LifecycleTodo } from "@/api/workbench";

export type WorkbenchTodo = {
  id: string;
  source: "approval" | "lifecycle";
  title: string;
  docType: string;
  docId: string;
  dueAt: string | null;
  route: string | null;
};

function dueTime(value: string | null): number {
  if (!value) return Number.POSITIVE_INFINITY;
  const time = Date.parse(value);
  return Number.isFinite(time) ? time : Number.POSITIVE_INFINITY;
}

export function mergeWorkbenchTodos(
  approval: ApprovalTask[],
  lifecycle: LifecycleTodo[],
): WorkbenchTodo[] {
  const items: WorkbenchTodo[] = [
    ...lifecycle.map((item, index) => ({
      id: item.docId ?? `lifecycle-${index}`,
      source: "lifecycle" as const,
      title: item.title ?? item.docNo ?? item.docType ?? "待办",
      docType: item.docType ?? "",
      docId: item.docId ?? "",
      dueAt: item.dueAt ?? null,
      route: item.docType === "EQUIP_CHANGE" && (!item.docId || item.route !== "/asset/changes/" + item.docId)
        ? null : item.route ?? null,
    })),
    ...approval.map((item) => ({
      id: item.id ?? `approval:${item.docType ?? ""}:${item.docId ?? item.instanceId ?? "unknown"}`,
      source: "approval" as const,
      title: item.docTitle ?? item.docType ?? "审批待办",
      docType: item.docType ?? "",
      docId: item.docId ?? "",
      dueAt: item.dueAt ?? null,
      route: item.id ? "/approval/todo?taskId=" + encodeURIComponent(item.id) : null,
    })),
  ];
  return items
    .map((item, index) => ({ item, index }))
    .sort((left, right) => dueTime(left.item.dueAt) - dueTime(right.item.dueAt) || left.index - right.index)
    .map(({ item }) => item);
}
