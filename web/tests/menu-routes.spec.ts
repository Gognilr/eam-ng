import { describe, expect, it } from "vitest";
import { registerMenuRoutes, router, routesForMenuPath } from "@/app/router";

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

  it("registers WP-1.14 tool views only for their server menus", () => {
    expect(routesForMenuPath("/imports").map((r) => r.name)).toEqual(["imports", "import-receipt"]);
    expect(routesForMenuPath("/print/templates").map((r) => r.name)).toEqual(["print-templates"]);
    expect(routesForMenuPath("/search").map((r) => r.name)).toEqual(["search"]);
    expect(routesForMenuPath("/ops").map((r) => r.name)).toEqual(["ops"]);

    const receipt = "/imports/receipts/00000000-0000-4000-8000-000000000001";
    const menus = (routePath: string) => [{ code: routePath, name: routePath, routePath, children: [] }];
    expect(routesForMenuPath(receipt)).toEqual([]);
    try {
      registerMenuRoutes(menus("/search"));
      expect(router.resolve(receipt).name).toBe("not-available");
      registerMenuRoutes(menus("/imports"));
      expect(router.resolve(receipt).name).toBe("import-receipt");
      registerMenuRoutes(menus("/search"));
      expect(router.resolve(receipt).name).toBe("not-available");
    } finally {
      registerMenuRoutes([]);
    }
  });
});
