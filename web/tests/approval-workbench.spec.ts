import { describe, expect, it } from "vitest";
import type { ApprovalTask } from "@/api/approval";
import { routesForMenuPath } from "@/app/router";
import { availableTaskActions } from "@/modules/approval/available-actions";

describe("approval workbench", () => {
  it("maps todo and flow menus to approval module pages", () => {
    expect(routesForMenuPath("/approval/todo").map((route) => route.name)).toEqual([
      "approval-todo",
    ]);
    expect(routesForMenuPath("/approval/flows").map((route) => route.name)).toEqual([
      "approval-flows",
    ]);
  });

  it("shows only server supplied task actions", () => {
    const pendingWithoutActions = {
      status: "PENDING",
      availableActions: [],
    } as unknown as ApprovalTask;
    const transferOnly = {
      status: "PENDING",
      availableActions: ["TRANSFER", "UNKNOWN"],
    } as unknown as ApprovalTask;

    expect(availableTaskActions(pendingWithoutActions)).toEqual([]);
    expect(availableTaskActions(transferOnly)).toEqual(["TRANSFER"]);
  });
});
