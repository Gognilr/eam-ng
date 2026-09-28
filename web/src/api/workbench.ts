import type { components } from "./generated/schema";
import { client, unwrap } from "./client";

export type MessagePage = components["schemas"]["MessagePage"];

export function listMessages(page = 1, size = 20): Promise<MessagePage> {
  return client
    .GET("/api/v1/notify/messages", { params: { query: { page, size } } })
    .then((result) => unwrap(result));
}
