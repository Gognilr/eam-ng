import type { components } from "./generated/schema";
import { client, unwrap } from "./client";

type Archive = components["schemas"]["EquipmentArchiveRef"];
export type AssessmentResult = { state: "verified"; archive: Archive } | { state: "unverified"; message: string };

export function assessTechnicalCondition(id: string, body: components["schemas"]["EquipmentStatusChangeRequest"], signal: AbortSignal) {
  return client.POST("/api/v1/asset/equipments/{id}/actions/set-tech-status", {
    params: { path: { id } }, body, signal,
  }).then(unwrap);
}

export function readAssessmentArchive(id: string, signal: AbortSignal) {
  return client.GET("/api/v1/asset/equipments/{id}", {
    params: { path: { id } }, signal, cache: "no-store",
  }).then(unwrap);
}

export function setEquipmentUseStatus(id: string, body: components["schemas"]["EquipmentStatusChangeRequest"], signal: AbortSignal) {
  return client.POST("/api/v1/asset/equipments/{id}/actions/set-use-status", {
    params: { path: { id } }, body, signal,
  }).then(unwrap);
}
