import type { components } from "./generated/schema";
import { client, unwrap } from "./client";

export type TodoPage = components["schemas"]["TodoPage"];
export type MessagePage = components["schemas"]["MessagePage"];
export type ApprovalTask = components["schemas"]["ApprovalTaskView"];

export function listTodos(): Promise<TodoPage> {
  return client.GET("/api/v1/approval/todo").then((result) => unwrap(result));
}

export function approveTask(id: string, version: number, opinion: string): Promise<void> {
  return client
    .POST("/api/v1/approval/tasks/{id}/actions/approve", {
      params: { path: { id } },
      body: { version, opinion },
    })
    .then((result) => unwrap(result))
    .then(() => undefined);
}

export function listMessages(page = 1, size = 20): Promise<MessagePage> {
  return client
    .GET("/api/v1/notify/messages", { params: { query: { page, size } } })
    .then((result) => unwrap(result));
}
