import { describe, expect, it } from "vitest";
import { csrfHeaders, csrfToken } from "@/api/csrf";

describe("CSRF header", () => {
  it("reads and decodes the CSRF cookie", () => {
    expect(csrfToken("theme=light; XSRF-TOKEN=a%2Bb%3D")).toBe("a+b=");
  });

  it("adds the header only to unsafe requests", () => {
    expect(csrfHeaders("GET", "XSRF-TOKEN=token").has("X-XSRF-TOKEN")).toBe(false);
    expect(csrfHeaders("POST", "XSRF-TOKEN=token").get("X-XSRF-TOKEN")).toBe("token");
  });
});
