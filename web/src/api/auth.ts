import type { components } from "./generated/schema";
import { client, requireOk, unwrap } from "./client";

export type CurrentUser = components["schemas"]["CurrentUser"];

async function refreshCsrfToken(): Promise<void> {
  await client.GET("/api/v1/iam/auth/csrf").then((result) => unwrap(result));
}

export async function login(username: string, password: string): Promise<CurrentUser> {
  await refreshCsrfToken();
  const user = await client
    .POST("/api/v1/iam/auth/login", { body: { username, password } })
    .then((result) => unwrap(result));
  await refreshCsrfToken();
  return user;
}

export function currentUser(): Promise<CurrentUser> {
  return client.GET("/api/v1/iam/auth/me").then((result) => unwrap(result));
}

export async function logout(): Promise<void> {
  await client.POST("/api/v1/iam/auth/logout").then((result) => requireOk(result));
  await refreshCsrfToken();
}

export function changePassword(currentPassword: string, newPassword: string): Promise<void> {
  return client
    .POST("/api/v1/iam/auth/change-password", {
      body: { currentPassword, newPassword },
    })
    .then((result) => requireOk(result));
}
