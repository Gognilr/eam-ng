import { describe, expect, it } from "vitest";
import type { ApprovalTask } from "@/api/approval";
import type { components } from "@/api/generated/schema";
import { mergeWorkbenchTodos } from "@/modules/workbench/todo-list";

type LifecycleTodo = components["schemas"]["TodoItem"];

function approval(id: string, dueAt: string | null): ApprovalTask {
  return {
    id,
    instanceId: "instance",
    docType: "DEMO_REQ",
    docId: id,
    docTitle: `审批 ${id}`,
    nodeName: "审核",
    createdAt: "2026-10-01T09:00:00Z",
    version: 1,
    status: "PENDING",
    dueAt,
    doneAt: null,
    delegatedFromUserId: null,
    delegatedFromUserName: null,
    availableActions: [],
  } as unknown as ApprovalTask;
}

function lifecycle(id: string, dueAt: string | null): LifecycleTodo {
  return {
    docType: "DEMO_REQ",
    docId: id,
    docNo: id,
    title: `处理 ${id}`,
    todoType: "REVIEW",
    ...(dueAt ? { dueAt } : {}),
    route: "/demo/requests",
  };
}

describe("AC-LC-007 platform workbench", () => {
  it("merges current-user approval and lifecycle todos by due time, with undated items last", () => {
    const items = mergeWorkbenchTodos(
      [approval("approval-late", "2026-10-03T09:00:00Z"), approval("approval-undated", null)],
      [lifecycle("lifecycle-early", "2026-10-01T09:00:00Z")],
    );

    expect(items.map((item) => item.id)).toEqual([
      "lifecycle-early",
      "approval-late",
      "approval-undated",
    ]);
    expect(items.every((item) => item.route?.startsWith("/") === true)).toBe(true);
  });

  it("returns an empty worklist when the platform APIs return no items", () => {
    expect(mergeWorkbenchTodos([], [])).toEqual([]);
  });
});
