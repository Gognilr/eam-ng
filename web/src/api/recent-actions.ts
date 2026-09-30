const recent: Array<{ at: string; actionCode: string; route: string }> = [];
export function clearRecentActions(): void {
  recent.length = 0;
}
export function rememberRequest(method: string): void {
  recent.push({
    at: new Date().toISOString(),
    actionCode: `http.${method.toLowerCase()}`,
    route: window.location.pathname,
  });
  recent.splice(0, Math.max(0, recent.length - 30)); // hardcode-ok: Q-199 操作记录资源上限
}
export function recentActions(): ReadonlyArray<{ at: string; actionCode: string; route: string }> {
  return recent.map((item) => ({ ...item }));
}
