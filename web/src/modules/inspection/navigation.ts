import type { LocationQuery } from "vue-router";

export function queryText(query: LocationQuery, key: string): string {
  const value = query[key];
  return typeof value === "string" ? value : "";
}

export function queryPage(query: LocationQuery, key = "page"): number {
  const page = Number(queryText(query, key));
  return Number.isSafeInteger(page) && page > 0 ? page : 1;
}

export function queryFlag(query: LocationQuery, name: string): boolean | undefined {
  const value = queryText(query, name);
  if (value === "yes") return true;
  if (value === "no") return false;
}
