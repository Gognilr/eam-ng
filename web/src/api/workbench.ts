import type { components } from "./generated/schema";
import { client, unwrap } from "./client";

export type MessagePage = components["schemas"]["MessagePage"];
export type LifecycleTodo = components["schemas"]["TodoItem"];

export function listMessages(page = 1, size = 20, signal?: AbortSignal): Promise<MessagePage> {
  return client
    .GET("/api/v1/notify/messages", { signal, params: { query: { page, size } } })
    .then((result) => unwrap(result));
}

export function listLifecycleTodos(limit = 20): Promise<LifecycleTodo[]> {
  return client
    .GET("/api/v1/lifecycle/todos", { params: { query: { limit } } })
    .then((result) => unwrap(result));
}
