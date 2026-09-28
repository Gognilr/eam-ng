const unsafeMethods = new Set(["POST", "PUT", "PATCH", "DELETE"]);

export function csrfToken(cookieText: string): string | undefined {
  const match = cookieText.split(";").map((part) => part.trim()).find((part) => part.startsWith("XSRF-TOKEN="));
  if (!match) return undefined;
  const token = match.slice("XSRF-TOKEN=".length);
  try {
    return decodeURIComponent(token);
  } catch {
    return token;
  }
}

export function csrfHeaders(method: string, cookieText: string): Headers {
  const headers = new Headers();
  const token = csrfToken(cookieText);
  if (unsafeMethods.has(method.toUpperCase()) && token) {
    headers.set("X-XSRF-TOKEN", token);
  }
  return headers;
}
