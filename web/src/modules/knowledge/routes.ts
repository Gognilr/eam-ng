import type { RouteRecordRaw } from "vue-router";

function route(path: string, name: string, menuPath: string): RouteRecordRaw {
  return {
    path: path.slice(1), name, meta: { pageCode: name, menuPath },
    component: () => import("./LearningWorkspace.vue"),
  };
}
export const learningRoutes = {
  "/knowledge": [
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
