import { client, unwrap } from "./client";
import type { components, paths } from "./generated/schema";

export type InspectionSchema = components["schemas"];
export type AnomalyQuery = NonNullable<paths["/api/v1/inspection/anomalies"]["get"]["parameters"]["query"]>;
export type AnomalyAction = "to-repair" | "onsite-fixed" | "observe" | "recheck-ok" | "invalidate";
export type PlanQuery = NonNullable<
  paths["/api/v1/inspection/plans"]["get"]["parameters"]["query"]
>;
export type TaskQuery = NonNullable<
  paths["/api/v1/inspection/tasks"]["get"]["parameters"]["query"]
>;
export type StatisticsQuery =
  paths["/api/v1/inspection/tasks/statistics"]["get"]["parameters"]["query"];
export type RecordQuery = NonNullable<
  paths["/api/v1/inspection/records"]["get"]["parameters"]["query"]
>;
export type SeriesQuery = paths["/api/v1/inspection/series"]["get"]["parameters"]["query"];
export type CatalogQuery = { page?: number; size?: number; q?: string; enabled?: boolean };
export type Catalog = "routes" | "checkpoints" | "obj-groups";
type Schema = InspectionSchema;

const read = (signal: AbortSignal) => ({ signal, cache: "no-store" as const });
const write = (key: string, signal: AbortSignal) => ({
  header: { "Idempotency-Key": key },
  signal,
});

export const inspection = {
  anomalies: (query: AnomalyQuery, signal: AbortSignal) =>
    client.GET("/api/v1/inspection/anomalies", { ...read(signal), params: { query } }).then(unwrap),
  anomaly: (id: string, signal: AbortSignal) =>
    client.GET("/api/v1/inspection/anomalies/{id}", { ...read(signal), params: { path: { id } } }).then(unwrap),
  anomalyTarget: (query: { code: string; location: boolean }, signal: AbortSignal) =>
    client.GET("/api/v1/inspection/anomalies/target", { ...read(signal), params: { query } }).then(unwrap),
  reportAnomaly: (body: Schema["AnomalyReport"], key: string, signal: AbortSignal) =>
    client.POST("/api/v1/inspection/anomalies", { body, signal, params: { header: write(key, signal).header } }).then(unwrap),
  handleAnomaly(id: string, action: AnomalyAction, body: Schema["AnomalyHandling"], key: string, signal: AbortSignal) {
    const path = `/api/v1/inspection/anomalies/{id}/actions/${action}` as const;
    return client.POST(path, { body, signal, params: { path: { id }, header: write(key, signal).header } }).then(unwrap);
  },
  checkOptions: (signal: AbortSignal) =>
    client.GET("/api/v1/inspection/class-items/options", read(signal)).then(unwrap),
  standardEquipment: (page: number, size: number, signal: AbortSignal) =>
    client
      .GET("/api/v1/inspection/class-items/equipments", {
        ...read(signal),
        params: { query: { page, size } },
      })
      .then(unwrap),
  routeEquipment: (page: number, size: number, signal: AbortSignal) =>
    client
      .GET("/api/v1/inspection/routes/equipments", {
        ...read(signal),
        params: { query: { page, size } },
      })
      .then(unwrap),
  classes: (parentId: string | undefined, signal: AbortSignal) =>
    client
      .GET("/api/v1/asset/classes/tree", { ...read(signal), params: { query: { parentId } } })
      .then(unwrap),
  locations: (parentId: string | undefined, signal: AbortSignal) =>
    client
      .GET("/api/v1/asset/locations/tree", { ...read(signal), params: { query: { parentId } } })
      .then(unwrap),
  location: (id: string, signal: AbortSignal) =>
    client
      .GET("/api/v1/asset/locations/{id}", { ...read(signal), params: { path: { id } } })
      .then(unwrap),
  orgs: (signal: AbortSignal) =>
    client
      .GET("/api/v1/org/units", { ...read(signal), params: { query: { includeDisabled: true } } })
      .then(unwrap),
  posts: (orgUnitId: string, signal: AbortSignal) =>
    client
      .GET("/api/v1/org/posts", {
        ...read(signal),
        params: { query: { orgUnitId, includeDisabled: true } },
      })
      .then(unwrap),
  positionGroups: (signal: AbortSignal) =>
    client.GET("/api/v1/asset/position-groups", read(signal)).then(unwrap),
  standard: (classId: string, signal: AbortSignal) =>
    client
      .GET("/api/v1/inspection/class-items", { ...read(signal), params: { query: { classId } } })
      .then(unwrap),
  equipmentItems: (equipmentId: string, signal: AbortSignal) =>
    client
      .GET("/api/v1/inspection/equipments/{equipmentId}/items", {
        ...read(signal),
        params: { path: { equipmentId } },
      })
      .then(unwrap),
  differences: (equipmentId: string, signal: AbortSignal) =>
    client
      .GET("/api/v1/inspection/equipments/{equipmentId}/items/differences", {
        ...read(signal),
        params: { path: { equipmentId } },
      })
      .then(unwrap),
  applicable: (
    equipmentId: string,
    layer: Schema["CheckDefinition"]["layer"],
    signal: AbortSignal,
  ) =>
    client
      .GET("/api/v1/inspection/equipments/{equipmentId}/items/applicable", {
        ...read(signal),
        params: { path: { equipmentId }, query: { layer } },
      })
      .then(unwrap),
  saveStandard(
    classId: string,
    id: string | undefined,
    body: Schema["CheckWrite"],
    key: string,
    signal: AbortSignal,
  ) {
    const { header } = write(key, signal);
    return id
      ? client
          .PUT("/api/v1/inspection/class-items/{id}", {
            body,
            signal,
            params: { path: { id }, query: { classId }, header },
          })
          .then(unwrap)
      : client
          .POST("/api/v1/inspection/class-items", {
            body,
            signal,
            params: { query: { classId }, header },
          })
          .then(unwrap);
  },
  saveEquipmentItem(
    equipmentId: string,
    id: string | undefined,
    body: Schema["CheckWrite"],
    key: string,
    signal: AbortSignal,
  ) {
    const { header } = write(key, signal);
    return id
      ? client
          .PUT("/api/v1/inspection/equipments/{equipmentId}/items/{id}", {
            body,
            signal,
            params: { path: { equipmentId, id }, header },
          })
          .then(unwrap)
      : client
          .POST("/api/v1/inspection/equipments/{equipmentId}/items", {
            body,
            signal,
            params: { path: { equipmentId }, header },
          })
          .then(unwrap);
  },
  preview: (body: Schema["StandardSelection"], signal: AbortSignal) =>
    client.POST("/api/v1/inspection/class-items/actions/preview", { body, signal }).then(unwrap),
  propagate: (body: Schema["PropagateRequest"], signal: AbortSignal) =>
    client.POST("/api/v1/inspection/class-items/actions/propagate", { body, signal }).then(unwrap),
  checkpoints: (query: CatalogQuery, signal: AbortSignal) =>
    client
      .GET("/api/v1/inspection/checkpoints", { ...read(signal), params: { query } })
      .then(unwrap),
  routes: (query: CatalogQuery, signal: AbortSignal) =>
    client.GET("/api/v1/inspection/routes", { ...read(signal), params: { query } }).then(unwrap),
  groups: (query: CatalogQuery, signal: AbortSignal) =>
    client
      .GET("/api/v1/inspection/obj-groups", { ...read(signal), params: { query } })
      .then(unwrap),
  checkpoint: (id: string, signal: AbortSignal) =>
    client
      .GET("/api/v1/inspection/checkpoints/{id}", { ...read(signal), params: { path: { id } } })
      .then(unwrap),
  route: (id: string, signal: AbortSignal) =>
    client
      .GET("/api/v1/inspection/routes/{id}", { ...read(signal), params: { path: { id } } })
      .then(unwrap),
  group: (id: string, signal: AbortSignal) =>
    client
      .GET("/api/v1/inspection/obj-groups/{id}", { ...read(signal), params: { path: { id } } })
      .then(unwrap),
  saveCheckpoint(
    id: string | undefined,
    body: Schema["CheckpointWrite"],
    key: string,
    signal: AbortSignal,
  ) {
    const { header } = write(key, signal);
    return id
      ? client
          .PUT("/api/v1/inspection/checkpoints/{id}", {
            body,
            signal,
            params: { path: { id }, header },
          })
          .then(unwrap)
      : client
          .POST("/api/v1/inspection/checkpoints", { body, signal, params: { header } })
          .then(unwrap);
  },
  saveRoute(id: string | undefined, body: Schema["RouteWrite"], key: string, signal: AbortSignal) {
    const { header } = write(key, signal);
    return id
      ? client
          .PUT("/api/v1/inspection/routes/{id}", { body, signal, params: { path: { id }, header } })
          .then(unwrap)
      : client.POST("/api/v1/inspection/routes", { body, signal, params: { header } }).then(unwrap);
  },
  saveGroup(id: string | undefined, body: Schema["GroupWrite"], key: string, signal: AbortSignal) {
    const { header } = write(key, signal);
    return id
      ? client
          .PUT("/api/v1/inspection/obj-groups/{id}", {
            body,
            signal,
            params: { path: { id }, header },
          })
          .then(unwrap)
      : client
          .POST("/api/v1/inspection/obj-groups", { body, signal, params: { header } })
          .then(unwrap);
  },
  plans: (query: PlanQuery, signal: AbortSignal) =>
    client.GET("/api/v1/inspection/plans", { ...read(signal), params: { query } }).then(unwrap),
  plan: (id: string, signal: AbortSignal) =>
    client
      .GET("/api/v1/inspection/plans/{id}", { ...read(signal), params: { path: { id } } })
      .then(unwrap),
  targets: (targetKind: "ROUTE" | "OBJ_GROUP", query: CatalogQuery, signal: AbortSignal) =>
    client
      .GET("/api/v1/inspection/plans/targets", {
        ...read(signal),
        params: { query: { targetKind, page: query.page, size: query.size, q: query.q } },
      })
      .then(unwrap),
  shifts: (ownerOrgId: string, signal: AbortSignal) =>
    client
      .GET("/api/v1/inspection/plans/shifts", {
        ...read(signal),
        params: { query: { ownerOrgId } },
      })
      .then(unwrap),
  savePlan(id: string | undefined, body: Schema["PlanWrite"], key: string, signal: AbortSignal) {
    const { header } = write(key, signal);
    return id
      ? client
          .PUT("/api/v1/inspection/plans/{id}", { body, signal, params: { path: { id }, header } })
          .then(unwrap)
      : client.POST("/api/v1/inspection/plans", { body, signal, params: { header } }).then(unwrap);
  },
  planAction(
    id: string,
    action: "pause" | "resume",
    body: Schema["PlanAction"],
    key: string,
    signal: AbortSignal,
  ) {
    const { header } = write(key, signal);
    const path =
      action === "pause"
        ? "/api/v1/inspection/plans/{id}/actions/pause"
        : "/api/v1/inspection/plans/{id}/actions/resume";
    return client.POST(path, { body, signal, params: { path: { id }, header } }).then(unwrap);
  },
  unitAction(
    action: "pause-by-unit" | "resume-by-unit",
    body: Schema["UnitPlanAction"],
    key: string,
    signal: AbortSignal,
  ) {
    const { header } = write(key, signal);
    const path =
      action === "pause-by-unit"
        ? "/api/v1/inspection/plans/actions/pause-by-unit"
        : "/api/v1/inspection/plans/actions/resume-by-unit";
    return client.POST(path, { body, signal, params: { header } }).then(unwrap);
  },
  tasks: (query: TaskQuery, signal: AbortSignal) =>
    client.GET("/api/v1/inspection/tasks", { ...read(signal), params: { query } }).then(unwrap),
  task: (id: string, signal: AbortSignal) =>
    client
      .GET("/api/v1/inspection/tasks/{id}", { ...read(signal), params: { path: { id } } })
      .then(unwrap),
  statistics: (query: StatisticsQuery, signal: AbortSignal) =>
    client
      .GET("/api/v1/inspection/tasks/statistics", { ...read(signal), params: { query } })
      .then(unwrap),
  execution: (id: string, signal: AbortSignal) =>
    client
      .GET("/api/v1/inspection/tasks/{id}/execution", { ...read(signal), params: { path: { id } } })
      .then(unwrap),
  records: (query: RecordQuery, signal: AbortSignal) =>
    client.GET("/api/v1/inspection/records", { ...read(signal), params: { query } }).then(unwrap),
  record: (id: string, signal: AbortSignal) =>
    client
      .GET("/api/v1/inspection/records/{id}", { ...read(signal), params: { path: { id } } })
      .then(unwrap),
  series: (query: SeriesQuery, signal: AbortSignal) =>
    client.GET("/api/v1/inspection/series", { ...read(signal), params: { query } }).then(unwrap),
  photo: (id: string, signal: AbortSignal) =>
    client
      .GET("/api/v1/file/files/{id}/content", {
        ...read(signal),
        parseAs: "blob",
        redirect: "error",
        params: { path: { id } },
      })
      .then(unwrap),
};
