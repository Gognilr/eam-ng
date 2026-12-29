import type { RouteRecordRaw } from "vue-router";

function route(path: string, name: string, menuPath: string): RouteRecordRaw {
  return {
    path: path.slice(1), name, meta: { pageCode: name, menuPath },
    component: () => import("./LearningWorkspace.vue"),
  };
}
function gateRoutes(key: string, page: string): RouteRecordRaw[] {
  return ["", "/:id"].map(suffix => ({
    path: "contractor/" + key + suffix,
    name: page + (suffix ? ".detail" : ".list"),
    meta: { pageCode: page, menuPath: "/contractor/" + key },
    component: () => import("../contractor/GateWorkspace.vue"),
  }));
}
export const learningRoutes = {
  "/contractor/entries": gateRoutes("entries", "contractor.entry"),
  "/contractor/passes": gateRoutes("passes", "contractor.pass"),
  "/contractor/gate": gateRoutes("gate", "contractor.gate"),
  "/contractor/materials": gateRoutes("materials", "contractor.material"),
  "/contractor/presence": gateRoutes("presence", "contractor.presence"),
  "/contractor/access": gateRoutes("access", "contractor.access"),
  "/contractor/cameras": gateRoutes("cameras", "contractor.cameras"),
  "/knowledge": [
    { path: "knowledge/drawings/:id?", name: "knowledge.drawing.list", meta: { pageCode: "knowledge.drawing.list", menuPath: "/knowledge" },
      component: () => import("./DrawingsDesk.vue") },
    route("/knowledge", "knowledge.document.list", "/knowledge"),
    route("/knowledge/documents/:id", "knowledge.document.detail", "/knowledge"),
  ],
  "/contractor": [
    route("/contractor", "contractor.company.list", "/contractor"),
    route("/contractor/companies/:id", "contractor.company.detail", "/contractor"),
    route("/contractor/admissions/:review", "contractor.admission.detail", "/contractor"),
  ],
  "/contractor/training": [route("/contractor/training", "contractor.training.list", "/contractor/training")],
  "/org/appointments": [route("/org/appointments", "org.person.appointments", "/org/appointments")],
};
