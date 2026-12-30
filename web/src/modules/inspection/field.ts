const localMinuteLength = "YYYY-MM-DDTHH:mm".length;
import { rawRequest } from "@/api/client";
import type { InspectionSchema as S } from "@/api/inspection";
import { useInspectionWrite } from "./requests";

export const readField = <T>(path: string, signal: AbortSignal) =>
  rawRequest<T>("/api/v1/" + path, { method: "GET", cache: "no-store", signal });

export function fieldWrite() {
  const write = useInspectionWrite();
  function send<T = S["FieldResult"]>(path: string, body: unknown, accepted: (value: T) => void) {
    return write.submit({ path, body }, (key, signal) => rawRequest<T>("/api/v1/" + path, {
      method: "POST", signal, body: JSON.stringify(body),
      headers: { "Content-Type": "application/json", "Idempotency-Key": key },
    }), accepted);
  }
  return { ...write, send };
}

export function factoryTime(value: string) {
  return value ? value + (value.length === localMinuteLength ? ":00" : "") + "+08:00" : undefined;
}
