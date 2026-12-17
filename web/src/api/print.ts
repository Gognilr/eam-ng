import type { components } from "./generated/schema";
import { client, unwrap } from "./client";
export type PrintTemplate = components["schemas"]["PrintTemplateView"];
export type PrintVersion = components["schemas"]["PrintVersionView"];
export const availablePrintTemplates = (docType: string) =>
  client.GET("/api/v1/print/templates", { params: { query: { docType } } }).then(unwrap);
export const renderPrintHtml = (template: string, docId: string) =>
  client
    .GET("/api/v1/print/render", { params: { query: { template, docId } }, parseAs: "text" })
    .then(unwrap);
export const createPrintPdf = (template: string, docIds: string[]) =>
  client.POST("/api/v1/print/pdf", { body: { template, docIds } }).then(unwrap);
export const getPrintJob = (id: string) =>
  client.GET("/api/v1/print/jobs/{id}", { params: { path: { id } } }).then(unwrap);
export const printTemplates = () => client.GET("/api/v1/print/admin/templates").then(unwrap);
export const printTemplate = (id: string, signal?: AbortSignal) =>
  client.GET("/api/v1/print/admin/templates/{id}", { signal, params: { path: { id } } }).then(unwrap);
export const createPrintTemplate = (body: components["schemas"]["PrintTemplateCreateRequest"]) =>
  client.POST("/api/v1/print/admin/templates", { body }).then(unwrap);
export const createPrintDraft = (id: string) =>
  client
    .POST("/api/v1/print/admin/templates/{id}/versions", { params: { path: { id } } })
    .then(unwrap);
export const savePrintVersion = (
  id: string,
  body: components["schemas"]["PrintVersionSaveRequest"],
) =>
  client.PUT("/api/v1/print/admin/versions/{id}", { params: { path: { id } }, body }).then(unwrap);
export const publishPrintVersion = (id: string, version: number) =>
  client
    .POST("/api/v1/print/admin/versions/{id}/actions/publish", {
      params: { path: { id } },
      body: { version },
    })
    .then(unwrap);
export const previewPrintVersion = (id: string, signal?: AbortSignal) =>
  client
    .GET("/api/v1/print/admin/versions/{id}/preview", { signal, params: { path: { id } } })
    .then(unwrap);
