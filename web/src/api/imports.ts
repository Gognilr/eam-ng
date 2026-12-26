import type { components } from "./generated/schema";
import { client, unwrap } from "./client";
export type ImportDefinition = components["schemas"]["ImportDefinitionView"];
export type ImportJob = components["schemas"]["ImportJobView"];
export const importDefinitions = () => client.GET("/api/v1/imports/defs").then(unwrap);
export const importJob = (id: string) =>
  client.GET("/api/v1/imports/jobs/{id}", { params: { path: { id } } }).then(unwrap);
export const createImport = (body: components["schemas"]["ImportJobCreateRequest"]) =>
  client.POST("/api/v1/imports/jobs", { body }).then(unwrap);
export const submitImportReview = (id: string, version: number) =>
  client.POST("/api/v1/imports/jobs/{id}/actions/submit-review", {
    params: { path: { id } }, body: { version },
  }).then(unwrap);
export const confirmImport = (id: string, version: number) =>
  client
    .POST("/api/v1/imports/jobs/{id}/actions/confirm", {
      params: { path: { id } },
      body: { version },
    })
    .then(unwrap);

export type ImportClass = components["schemas"]["ClassificationRef"];
export const importClasses = (parentId?: string) =>
  client.GET("/api/v1/asset/classes/tree", { params: { query: { parentId } } }).then(unwrap);
