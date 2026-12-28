import { onBeforeUnmount, ref } from "vue";
import type { components } from "@/api/generated/schema";
import { rawRequest, uploadFile } from "@/api/client";
import { ApiError, errorMessage } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";

export type Models = components["schemas"];
export const kb = "/api/v1/knowledge/";
export const ctr = "/api/v1/contractor/";
export const org = "/api/v1/org/";
export const read = <T>(url: string) => rawRequest<T>(url, { method: "GET", cache: "no-store" });
export function write<T = string>(url: string, body: unknown, method = "POST") {
  return rawRequest<T>(url, { method, headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) });
}
export function firstFile(event: Event) {
  return (event.target as HTMLInputElement).files?.[0];
}
export async function attach(file: File | undefined, category = "KB_SOURCE") {
  if (!file) return undefined;
  const { id } = await uploadFile(file, category);
  if (!id) throw new Error("原件上传未返回编号");
  return id;
}
export const textList = (value: string) => value.split(/[，,]/).map(item => item.trim()).filter(Boolean);
export function useWork() {
  const auth = useAuthStore();
  const error = ref("");
  const message = ref("");
  const busy = ref(false);
  const lost = ref(false);
  const owner = auth.user;
  let alive = true;
  onBeforeUnmount(() => { alive = false; });
  const current = () => alive && auth.user === owner && !lost.value;
  async function run(action: () => Promise<void>, receipt = "") {
    if (busy.value || !current()) return;
    busy.value = true;
    error.value = "";
    message.value = "";
    try {
      await action();
      if (current()) message.value = receipt;
    } catch (reason) {
      if (reason instanceof ApiError && [401, 403, 404].includes(reason.status)) lost.value = true;
      error.value = lost.value ? "资料不可见或授权已变化，请重新进入。" : errorMessage(reason);
    } finally { busy.value = false; }
  }
  return { auth, busy, error, message, lost, run, current };
}
