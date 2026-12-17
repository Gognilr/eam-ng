import { client, unwrap } from "./client";
export const searchDocuments = (q: string, types: string[], page: number, signal?: AbortSignal) =>
  client
    .GET("/api/v1/search", {
      signal,
      params: { query: { q, types: types.length ? types : undefined, page, size: 20 } },
    })
    .then(unwrap);
export const rebuildSearch = () => client.POST("/api/v1/search/admin/rebuild").then(unwrap);
export const searchRebuild = (id: string, signal?: AbortSignal) =>
  client.GET("/api/v1/search/admin/rebuilds/{id}", { signal, cache: "no-store", params: { path: { id } } }).then(unwrap);
