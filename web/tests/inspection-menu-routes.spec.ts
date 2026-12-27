import { describe, expect, it } from "vitest";
import { registerMenuRoutes, router } from "@/app/router";

describe("WP-3.1 巡检设置菜单", () => {
  it("按服务端菜单逐组注册，撤回菜单后原链接不可达", () => {
    const base = "/inspection";
    const id = "00000000-0000-4000-8000-000000000001";
    const menu = (path: string) => ({ code: path, name: path, routePath: path });
    const paths = [
      base + "/standards",
      base + "/routes/" + id,
      base + "/plans/" + id,
      base + "/tasks/" + id,
    ];
    try {
      registerMenuRoutes([
        menu(base + "/standards"),
        menu(base + "/routes"),
        menu(base + "/plans"),
        menu(base + "/tasks"),
      ]);
      expect(paths.map((path) => router.resolve(path).name)).toEqual([
        "inspection.standard.config",
        "inspection.route.detail",
        "inspection.plan.form",
        "inspection.task.detail",
      ]);
      registerMenuRoutes([menu(base + "/tasks")]);
      expect(paths.map((path) => router.resolve(path).name)).toEqual([
        "not-available",
        "not-available",
        "not-available",
        "inspection.task.detail",
      ]);
      expect(router.resolve(base + "/checkpoints/" + id).name).toBe("not-available");
    } finally {
      registerMenuRoutes([]);
    }
  });
});
