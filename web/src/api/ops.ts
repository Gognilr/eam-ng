import type { components } from "./generated/schema";
import { client, unwrap } from "./client";
import { ApiError } from "./problem";
export const opsHealth = () => client.GET("/api/v1/ops/health").then(unwrap);
export const opsHealthMonitor = () =>
  client
    .GET("/api/v1/ops/health-monitor")
    .then(unwrap)
    .then((value) => {
      const statuses = new Set([
        "UP",
        "DOWN",
        "MONITOR_FAILED",
        "SKIPPED_MAINTENANCE",
        "UNRESOLVED_MAINTENANCE",
        "STALE",
        "UNAVAILABLE",
      ]);
      const flags = [
        "restartAttempted",
        "restartSucceeded",
        "restartBlocked",
        "alarmRequired",
        "notificationRecorded",
      ] as const;
      if (
        !value ||
        !statuses.has(value.status ?? "") ||
        !flags.every((key) => typeof value[key] === "boolean") ||
        !Number.isInteger(value.consecutiveFailures) ||
        value.consecutiveFailures < 0 ||
        // hardcode-ok: Q-340/Q-416：0..100是服务器健康计数协议范围，不是浏览器告警阈值。
        value.consecutiveFailures > 100 ||
        (value.observedAt !== null &&
          (typeof value.observedAt !== "string" || !Number.isFinite(Date.parse(value.observedAt))))
      ) {
        throw new ApiError(200, { detail: "健康任务响应不完整，状态暂不可确认。" });
      }
      return value;
    });
export const opsTerminals = () =>
  client
    .GET("/api/v1/iam/devices")
    .then(unwrap)
    .then((value) => {
      if (!Array.isArray(value))
        throw new ApiError(200, { detail: "终端列表响应格式不符，请重新读取。" });
      return value;
    });
export const opsBackups = (signal?: AbortSignal) =>
  client.GET("/api/v1/ops/backups", { signal, cache: "no-store" })
    .then(async (result) => {
      const value = await unwrap(result);
      if (!Array.isArray(value?.runs) || typeof value.state?.overdue !== "boolean") {
        throw new ApiError(200, { detail: "备份状态响应不完整，无法确认最新记录。" });
      }
      return { ...value, reportedAt: result.response.headers.get("Date") };
    });
export const opsJobs = (signal?: AbortSignal) => client.GET("/api/v1/ops/jobs", { signal }).then(unwrap);
export const opsReleases = () => client.GET("/api/v1/ops/releases").then(unwrap);
export const currentMaintenanceNotice = () =>
  client
    .GET("/api/v1/ops/maintenance-notices/current")
    .then(unwrap)
    .then((value) => {
      if (
        !value ||
        !Object.prototype.hasOwnProperty.call(value, "current") ||
        value.current === undefined
      ) {
        throw new ApiError(200, { detail: "维护公告状态暂不可确认，请重新读取。" });
      }
      const notice = value.current;
      if (
        notice !== null &&
        (typeof notice !== "object" ||
          ![notice.title, notice.expectedImpact, notice.securityNote].every(
            (field) => typeof field === "string" && field.trim().length > 0,
          ) ||
          typeof notice.plannedStartAt !== "string" ||
          !Number.isFinite(Date.parse(notice.plannedStartAt)) ||
          (notice.expectedEndAt != null &&
            (typeof notice.expectedEndAt !== "string" ||
              !Number.isFinite(Date.parse(notice.expectedEndAt)))))
      ) {
        throw new ApiError(200, { detail: "维护公告内容不完整，状态暂不可确认。" });
      }
      return value;
    });
export const opsUsage = (from: string, to: string) =>
  client.GET("/api/v1/ops/usage", { params: { query: { from, to } } }).then(unwrap);
export const runOpsJob = (code: string) =>
  client.POST("/api/v1/ops/jobs/{code}/actions/run", { params: { path: { code } } }).then(unwrap);
export const feedbackList = () => client.GET("/api/v1/ops/feedback").then(unwrap);
export const submitFeedback = (body: components["schemas"]["FeedbackCommand"]) =>
  client.POST("/api/v1/ops/feedback", { body }).then(unwrap);
export const feedbackDetail = (id: string, signal?: AbortSignal) =>
  client.GET("/api/v1/ops/feedback/{id}", { signal, params: { path: { id } } }).then(unwrap);
export const handleFeedback = (id: string, action: string, version: number, resolution: string) =>
  client
    .POST("/api/v1/ops/feedback/{id}/actions/{action}", {
      params: { path: { id, action } },
      body: { version, resolution },
    })
    .then(unwrap);
