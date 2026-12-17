import type { components } from "./generated/schema";
import { client, unwrap } from "./client";

export type AttrTemplateSummary = components["schemas"]["AttrTemplateSummary"];
export type AttrTemplateDetail = components["schemas"]["AttrTemplateDetail"];
export type AttrVersionView = components["schemas"]["AttrVersionView"];
export type DictionaryTypeView = components["schemas"]["DictionaryTypeView"];

export function listAttrTemplates(): Promise<AttrTemplateSummary[]> {
  return client.GET("/api/v1/attr/templates").then((result) => unwrap(result));
}

export function getAttrTemplate(id: string, signal?: AbortSignal): Promise<AttrTemplateDetail> {
  return client.GET("/api/v1/attr/templates/{id}", { signal, params: { path: { id } } }).then(unwrap);
}

export function createAttrTemplate(
  body: components["schemas"]["TemplateCreateRequest"],
): Promise<AttrTemplateDetail> {
  return client.POST("/api/v1/attr/templates", { body }).then(unwrap);
}

export function createAttrDraft(
  id: string,
  changeNote: string,
): Promise<AttrVersionView> {
  return client
    .POST("/api/v1/attr/templates/{id}/versions", {
      params: { path: { id } },
      body: { changeNote },
    })
    .then(unwrap);
}

export function updateAttrDraft(
  id: string,
  body: components["schemas"]["UpdateVersionRequest"],
): Promise<AttrVersionView> {
  return client.PUT("/api/v1/attr/versions/{id}", { params: { path: { id } }, body }).then(unwrap);
}

export function publishAttrVersion(id: string, version: number): Promise<AttrVersionView> {
  return client
    .POST("/api/v1/attr/versions/{id}/actions/publish", {
      params: { path: { id } },
      body: { version },
    })
    .then(unwrap);
}

export function listDictionaries(): Promise<DictionaryTypeView[]> {
  return client.GET("/api/v1/config/dicts").then((result) => unwrap(result));
}
