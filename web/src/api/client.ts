import createClient from "openapi-fetch";
import type { paths } from "./generated/schema";
import { csrfHeaders } from "./csrf";
import { ApiError, problemFrom } from "./problem";

async function sessionFetch(request: Request): Promise<Response> {
  const headers = new Headers(request.headers);
  csrfHeaders(request.method, document.cookie).forEach((value, key) => headers.set(key, value));
  const securedRequest = new Request(request, { credentials: "same-origin", headers });
  const response = await fetch(securedRequest);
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

export async function requireOk(result: {
  response: Response;
  error?: unknown;
}): Promise<void> {
  if (!result.response.ok) {
    throw new ApiError(result.response.status, problemFrom(result.error));
  }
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
