import type { components } from "./generated/schema";
import { client, rawRequest, requireOk, unwrap } from "./client";

export type DemoRequestPage = components["schemas"]["DemoRequestPage"];
export type DemoRequestView = components["schemas"]["DemoRequestView"];
export type ApproverOption = components["schemas"]["ApproverOption"];

export function listDemoRequests(page = 1, size = 20): Promise<DemoRequestPage> {
  return client
    .GET("/api/v1/demo/requests", { params: { query: { page, size } } })
    .then((result) => unwrap(result));
}

export function getDemoRequest(id: string): Promise<DemoRequestView> {
  return client.GET("/api/v1/demo/requests/{id}", { params: { path: { id } } }).then(unwrap);
}

export function listApprovers(): Promise<ApproverOption[]> {
  return client.GET("/api/v1/demo/approvers").then((result) => unwrap(result));
}

export function createDemoRequest(body: {
  title: string;
  description?: string;
  approverUserId: string;
}): Promise<DemoRequestView> {
  return client.POST("/api/v1/demo/requests", { body }).then((result) => unwrap(result));
}

export function submitDemoRequest(id: string, version: number): Promise<DemoRequestView> {
  return client
    .POST("/api/v1/demo/requests/{id}/actions/submit", {
      params: { path: { id } },
      body: { version },
    })
    .then((result) => unwrap(result));
}

export function attachPhoto(id: string, fileId: string): Promise<void> {
  return client
    .POST("/api/v1/demo/requests/{id}/actions/attachments", {
      params: { path: { id } },
      body: { fileId, category: "PHOTO" },
    })
    .then((result) => requireOk(result));
}

export function uploadPhoto(file: File): Promise<components["schemas"]["FileInfo"]> {
  const form = new FormData();
  form.append("file", file, file.name);
  return rawRequest<components["schemas"]["FileInfo"]>(
    "/api/v1/file/files?category=PHOTO",
    { method: "POST", body: form },
  );
}

export function fileContentUrl(id: string, thumbnail = false): string {
  const suffix = thumbnail ? "thumbnail" : "content";
  return `/api/v1/file/files/${encodeURIComponent(id)}/${suffix}`;
}
