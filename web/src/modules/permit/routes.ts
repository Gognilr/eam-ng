import type { RouteRecordRaw } from "vue-router";

function entry(path: string, name: string, energy = false): RouteRecordRaw[] {
  return [{
    path: path.slice(1) + "/:id?", name, meta: { menuPath: path, pageCode: name },
    component: energy ? () => import("./EnergyDesk.vue") : () => import("./PermitDesk.vue"),
  }];
}

export const permitRoutes = {
  "/permits": entry("/permits", "permit.permit.list"),
  "/maint/permits": entry("/maint/permits", "maint.permit.list"),
  "/specialty/energy": entry("/specialty/energy", "specialty.energy.list", true),
};
