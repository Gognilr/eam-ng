import { describe, expect, it } from "vitest";
import { hasAvailableAction } from "@/utils/actions";

describe("availableActions", () => {
  it("uses only the action codes returned by the server", () => {
    expect(hasAvailableAction([{ code: "submit", label: "提交" }], "submit")).toBe(true);
    expect(hasAvailableAction([{ code: "submit", label: "提交" }], "attachments")).toBe(false);
    expect(hasAvailableAction(undefined, "submit")).toBe(false);
  });
});
