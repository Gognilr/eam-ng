import { describe, expect, it } from "vitest";
import { routesForMenuPath } from "@/app/router";

describe("server menu route registration", () => {
  it("uses only routes declared by the matching Web module", () => {
    expect(routesForMenuPath("/demo/requests").map((route) => route.name)).toEqual([
      "demo-requests",
      "demo-request-create",
      "demo-request-detail",
    ]);
    expect(routesForMenuPath("/rule/sets").map((route) => route.name)).toEqual(["rule-sets"]);
  });

  it("does not register unknown or empty server route paths", () => {
    expect(routesForMenuPath("/admin/unregistered")).toEqual([]);
    expect(routesForMenuPath(null)).toEqual([]);
  });
});
