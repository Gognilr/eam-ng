import { client, unwrap } from "./client";

// hardcode-ok: 窗口内每页最多显示五条，限制同时核对的单位数，不改变主台账的分页。
export const ownershipPageSize = 5;

export function getOwnerHistory(id: string, page: number, signal: AbortSignal) {
  return client.GET("/api/v1/asset/locations/{id}/owner-history", {
    params: { path: { id }, query: { page, size: ownershipPageSize } }, signal,
  }).then(unwrap);
}

export async function getOwnerName(id: string, signal: AbortSignal) {
  const unit = await client.GET("/api/v1/org/units/{id}", {
    params: { path: { id } }, signal,
  }).then(unwrap);
  if (unit.id !== id || !unit.name?.trim()) throw new Error("未能核对单位名称。");
  return { id, name: unit.name.trim() };
}
