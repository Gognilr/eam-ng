import type { components } from "./generated/schema";
import { client, requireOk, unwrap } from "./client";

export type MessagePage = components["schemas"]["MessagePage"];
export type NotifyMessage = components["schemas"]["NotifyMessage"];
export type NotifyPreference = components["schemas"]["NotifyPreference"];

export interface MessageFilters {
  unread?: boolean;
  category?: string;
}

export function listMessages(
  page = 1,
  size = 20,
  filters: MessageFilters = {},
): Promise<MessagePage> {
  return client
    .GET("/api/v1/notify/messages", {
      params: { query: { page, size, unread: filters.unread, category: filters.category } },
    })
    .then((result) => unwrap(result));
}

export async function markMessageRead(id: string): Promise<void> {
  await requireOk(await client.POST("/api/v1/notify/messages/{id}/actions/read", { params: { path: { id } } }));
}

export async function acknowledgeMessage(id: string): Promise<void> {
  await requireOk(await client.POST("/api/v1/notify/messages/{id}/actions/ack", { params: { path: { id } } }));
}

export async function markAllMessagesRead(): Promise<void> {
  await requireOk(await client.POST("/api/v1/notify/messages/actions/read-all"));
}

export function listNotifyPreferences(): Promise<NotifyPreference[]> {
  return client.GET("/api/v1/notify/prefs").then((result) => unwrap(result));
}

export async function saveNotifyPreferences(preferences: NotifyPreference[]): Promise<void> {
  await requireOk(await client.PUT("/api/v1/notify/prefs", { body: preferences }));
}
