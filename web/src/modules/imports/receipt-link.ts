import type { CurrentUser } from "@/api/auth";

// Same authenticated SPA session only. Neither preview, workbook, nor attachment is retained.
const recent = new WeakMap<CurrentUser, string>();
export const importReceiptPathId = "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";
const pattern = new RegExp("^" + importReceiptPathId + "$");

export function importReceiptId(value: unknown): string | undefined {
  return typeof value === "string" && pattern.test(value) ? value.toLowerCase() : undefined;
}
export function recentImportReceipt(user: CurrentUser | null): string | undefined {
  return user ? recent.get(user) : undefined;
}
export function rememberImportReceipt(user: CurrentUser | null, value: string): void {
  const id = importReceiptId(value);
  if (user && id) recent.set(user, id);
}
export function forgetImportReceipt(user: CurrentUser | null): void {
  if (user) recent.delete(user);
}
