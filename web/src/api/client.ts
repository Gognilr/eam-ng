import createClient from "openapi-fetch";
import type { paths } from "./generated/schema";
import { csrfHeaders } from "./csrf";
import { ApiError, problemFrom } from "./problem";
import { rememberRequest } from "./recent-actions";

async function sessionFetch(request: Request): Promise<Response> {
  const headers = new Headers(request.headers);
  csrfHeaders(request.method, document.cookie).forEach((value, key) => headers.set(key, value));
  const securedRequest = new Request(request, { credentials: "same-origin", headers });
  const response = await fetch(securedRequest);
  rememberRequest(request.method);
  const pathname = new URL(securedRequest.url).pathname;
  if (
    // hardcode-ok: HTTP 401 是协议中未认证响应的固定状态码。
    response.status === 401 &&
    pathname !== "/api/v1/iam/auth/login" &&
    pathname !== "/api/v1/iam/auth/me" &&
    pathname !== "/api/v1/iam/auth/logout"
  ) {
    window.dispatchEvent(new Event("eam:unauthorized"));
  }
  return response;
}

export const client = createClient<paths>({ baseUrl: window.location.origin, fetch: sessionFetch });

export async function unwrap<T>(result: {
  response: Response;
  data?: T;
  error?: unknown;
}): Promise<T> {
  if (!result.response.ok) {
    throw new ApiError(result.response.status, problemFrom(result.error));
  }
  if (result.data === undefined) {
    throw new ApiError(result.response.status, { detail: "服务器未返回预期内容。" });
  }
  return result.data;
}

export async function requireOk(result: { response: Response; error?: unknown }): Promise<void> {
  if (!result.response.ok) {
    throw new ApiError(result.response.status, problemFrom(result.error));
  }
}

/** 受控业务附件与无正文回执，沿用会话和防伪请求头。 */
export async function contractorResponse(path: string, init: RequestInit): Promise<Response> {
  if (!path.startsWith("/api/v1/contractor/")) throw new Error("无效的办理地址");
  const request = new Request(new URL(path, window.location.origin), { ...init, cache: "no-store" });
  const response = await sessionFetch(request);
  if (!response.ok) throw new ApiError(response.status, problemFrom(await response.json().catch(() => undefined)));
  return response;
}

export async function rawRequest<T>(path: string, init: RequestInit): Promise<T> {
  const request = new Request(new URL(path, window.location.origin), init);
  const response = await sessionFetch(request);
  if (!response.ok) {
    let body: unknown;
    try {
      body = await response.json();
    } catch {
      body = undefined;
    }
    throw new ApiError(response.status, problemFrom(body));
  }
  return (await response.json()) as T;
}

type DownloadOptions = {
  signal: AbortSignal;
  requestBody?: string;
  stillCurrent: () => boolean;
  validate: (file: Blob) => Promise<void>;
};

export async function downloadFile(path: string, name: string, options?: DownloadOptions): Promise<void> {
  const maySave = () => !options || (!options.signal.aborted && options.stillCurrent());
  if (!maySave()) return;
  const request = new Request(new URL(path, window.location.origin),
    options ? { signal: options.signal, cache: "no-store",
      ...(options.requestBody !== undefined ? { method: "POST", body: options.requestBody,
        headers: { "Content-Type": "application/json" } } : {}) } : undefined);
  const response = await sessionFetch(request);
  if (!maySave()) return;
  if (!response.ok) {
    throw new ApiError(response.status, problemFrom(await response.json().catch(() => undefined)));
  }
  const file = await response.blob();
  if (!maySave()) return;
  await options?.validate(file);
  if (!maySave()) return;
  const url = URL.createObjectURL(file);
  const link = document.createElement("a");
  link.href = url;
  link.download = name;
  document.body.append(link);
  link.click();
  link.remove();
  URL.revokeObjectURL(url);
}

export function uploadFile(
  file: File,
  category: string,
): Promise<import("./generated/schema").components["schemas"]["FileInfo"]> {
  const body = new FormData();
  body.set("file", file);
  body.set("category", category);
  return rawRequest("/api/v1/file/files", { method: "POST", body });
}

/** 模拟批次去重或挂起动作可无正文。 */
export async function submissionCommand(path: string, payload?: unknown): Promise<void> {
  if (!path.startsWith("/api/v1/submission/")) throw new Error("上报操作地址无效");
  const response = await sessionFetch(new Request(new URL(path, window.location.origin), {
    method: "POST", cache: "no-store",
    headers: { "Content-Type": "application/json" },
    body: payload === undefined ? undefined : JSON.stringify(payload),
  }));
  if (!response.ok) throw new ApiError(response.status, problemFrom(await response.json().catch(() => undefined)));
}
