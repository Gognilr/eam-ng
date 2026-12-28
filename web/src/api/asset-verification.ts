import { assetPageSize } from "./asset";
import { client, unwrap } from "./client";
import type { components } from "./generated/schema";

type Schemas = components["schemas"];
export type VerificationRecord = Schemas["VerificationRecordView"];
export type VerificationStatus = VerificationRecord["status"];
export type VerificationAction = "apply" | "reject" | "complete" | "withdraw";
export type VerificationCommand =
  | { action: "apply" | "reject"; body: Schemas["VerificationReviewParams"] }
  | { action: "complete" | "withdraw"; body: Schemas["VerificationCompleteParams"] };

export async function listVerificationRecords(page: number, status: VerificationStatus | undefined, signal: AbortSignal) {
  const result = await client.GET("/api/v1/asset/verify-records", {
    params: { query: { page, size: assetPageSize, status } }, signal, cache: "no-store",
  }).then(unwrap);
  if (result.page !== page || result.size !== assetPageSize || !Array.isArray(result.items)
    || typeof result.total !== "number" || !Number.isSafeInteger(result.total) || result.total < result.items.length) {
    throw new Error("未能核对列表回执。");
  }
  // 列表只呈现定位、筛选和回查所需字段，动作必须重新读取详情。
  const items = result.items.map(({ id, equipCode, locationCode, tagNo, result, status, reviewId,
    approvalResult, appliedVersion, verifiedAt }) => ({
    id, equipCode, locationCode, tagNo, result, status, approvalResult: reviewId ? approvalResult : undefined,
    appliedVersion, verifiedAt,
  }));
  return { items, total: result.total };
}

export async function readVerificationRecord(id: string, signal: AbortSignal) {
  const record = await client.GET("/api/v1/asset/verify-records/{id}", {
    params: { path: { id } }, signal, cache: "no-store",
  }).then(unwrap);
  if (record.id !== id || !Number.isSafeInteger(record.version) || record.version < 0
    || !Array.isArray(record.availableActions) || !Array.isArray(record.photos)) {
    throw new Error("未能核对原单回执。");
  }
  return record;
}

export function actOnVerification(id: string, command: VerificationCommand, signal: AbortSignal) {
  const { action, body } = command;
  const options = { params: { path: { id } }, signal, cache: "no-store" } as const;
  if (action === "withdraw") {
    return client.POST("/api/v1/asset/verify-records/{id}/actions/withdraw", { ...options, body }).then(unwrap);
  }
  if (action === "complete") {
    return client.POST("/api/v1/asset/verify-records/{id}/actions/complete", { ...options, body }).then(unwrap);
  }
  return client.POST(action === "apply"
    ? "/api/v1/asset/verify-records/{id}/actions/apply"
    : "/api/v1/asset/verify-records/{id}/actions/reject", { ...options, body }).then(unwrap);
}

export async function readVerificationPhoto(id: string, signal: AbortSignal): Promise<Blob> {
  const blob = await client.GET("/api/v1/file/files/{id}/content", {
    params: { path: { id } }, parseAs: "blob", signal, cache: "no-store", redirect: "error",
  }).then(unwrap);
  if (!blob.size || !["image/jpeg", "image/png", "image/webp"].includes(blob.type)) {
    throw new Error("无法显示此照片。");
  }
  return blob;
}
