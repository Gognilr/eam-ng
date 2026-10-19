import { afterEach, describe, expect, it } from "vitest";
import { flattenMenuTree, localRegisteredRoute, registerMenuRoutes, router } from "@/app/router";
import type { components } from "@/api/generated/schema";

type Menu = NonNullable<components["schemas"]["CurrentUser"]["menus"]>[number];

describe("AC-AUTHZ-008 server menu tree", () => {
  afterEach(() => registerMenuRoutes([]));

  it("preserves hierarchy and registers declared child routes", () => {
    const menus = [
      {
        code: "workbench",
        name: "工作台",
        children: [
          {
            code: "search:query",
            name: "全文检索",
            routePath: "/search",
            children: [],
          },
        ],
      },
    ] as Menu[];

    expect(flattenMenuTree(menus).map((item) => [item.code, item.depth])).toEqual([
      ["workbench", 0],
      ["search:query", 1],
    ]);

    registerMenuRoutes(menus);
    expect(router.hasRoute("search")).toBe(true);
    expect(router.hasRoute("workbench")).toBe(true);
  });

  it("removes routes omitted by the current server response and ignores unknown paths", () => {
    registerMenuRoutes([
      {
        code: "search:query",
        name: "全文检索",
        routePath: "/search",
        children: [],
      },
    ] as Menu[]);
    expect(router.hasRoute("search")).toBe(true);

    registerMenuRoutes([
      {
        code: "unregistered",
        name: "未声明模块",
        routePath: "/external/module",
        children: [],
      },
    ] as Menu[]);

    expect(router.hasRoute("search")).toBe(false);
    expect(router.resolve("/external/module").name).toBe("not-available");
    expect(router.hasRoute("workbench")).toBe(true);
    expect(localRegisteredRoute("/external/module")).toBeUndefined();
    expect(localRegisteredRoute("//invalid.example/path")).toBeUndefined();
  });

  it("keeps the authenticated root route on the workbench", () => {
    expect(router.resolve("/").name).toBe("workbench");
  });
});
