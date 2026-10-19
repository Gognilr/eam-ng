import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { login, logout } from "@/api/auth";

function jsonResponse(body: unknown): Response {
  return new Response(JSON.stringify(body), {
    status: 200,
    headers: { "Content-Type": "application/json" },
  });
}

describe("session CSRF lifecycle", () => {
  beforeEach(() => {
    document.cookie = "XSRF-TOKEN=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/";
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it("bootstraps a token before login and refreshes it after success", async () => {
    const requests: Request[] = [];
    vi.stubGlobal(
      "fetch",
      vi.fn(async (request: Request) => {
        requests.push(request);
        const pathname = new URL(request.url).pathname;
        if (pathname === "/api/v1/iam/auth/csrf") {
          const refreshed = requests.length === 1 ? "before-login" : "after-login";
          document.cookie = `XSRF-TOKEN=${refreshed}; path=/`;
          return jsonResponse({
            headerName: "X-XSRF-TOKEN",
            parameterName: "_csrf",
            token: refreshed,
          });
        }
        document.cookie = "XSRF-TOKEN=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/";
        return jsonResponse({
          id: "00000000-0000-7000-8000-000000000001",
          username: "temporary",
          permissions: [],
          menus: [],
        });
      }),
    );

    await login("temporary", "temporary-password");

    expect(requests.map((request) => request.method)).toEqual(["GET", "POST", "GET"]);
    expect(requests[1]?.headers.get("X-XSRF-TOKEN")).toBe("before-login");
    expect(document.cookie).toContain("XSRF-TOKEN=after-login");
  });

  it("refreshes the token after logout", async () => {
    document.cookie = "XSRF-TOKEN=before-logout; path=/";
    const requests: Request[] = [];
    vi.stubGlobal(
      "fetch",
      vi.fn(async (request: Request) => {
        requests.push(request);
        if (request.method === "POST") {
          document.cookie = "XSRF-TOKEN=; expires=Thu, 01 Jan 1970 00:00:00 GMT; path=/";
          return new Response(null, { status: 204 });
        }
        document.cookie = "XSRF-TOKEN=after-logout; path=/";
        return jsonResponse({
          headerName: "X-XSRF-TOKEN",
          parameterName: "_csrf",
          token: "after-logout",
        });
      }),
    );

    await logout();

    expect(requests.map((request) => request.method)).toEqual(["POST", "GET"]);
    expect(requests[0]?.headers.get("X-XSRF-TOKEN")).toBe("before-logout");
    expect(document.cookie).toContain("XSRF-TOKEN=after-logout");
  });
});
