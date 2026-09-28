import { describe, expect, it } from "vitest";
import { hasPermission } from "@/utils/permissions";

describe("server-provided permissions", () => {
  it("shows a control only when the exact permission is present", () => {
    expect(hasPermission(["demo:request:create"], "demo:request:create")).toBe(true);
    expect(hasPermission(["demo:request:create"], "demo:request:approve")).toBe(false);
    expect(hasPermission(undefined, "demo:request:create")).toBe(false);
  });
});
