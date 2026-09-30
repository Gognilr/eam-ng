import type { components } from "./generated/schema";
import { client, unwrap } from "./client";
export const opsHealth = () => client.GET("/api/v1/ops/health").then(unwrap);
export const opsBackups = () => client.GET("/api/v1/ops/backups").then(unwrap);
export const opsJobs = () => client.GET("/api/v1/ops/jobs").then(unwrap);
export const opsReleases = () => client.GET("/api/v1/ops/releases").then(unwrap);
export const opsUsage = (from: string, to: string) =>
  client.GET("/api/v1/ops/usage", { params: { query: { from, to } } }).then(unwrap);
export const runOpsJob = (code: string) =>
  client.POST("/api/v1/ops/jobs/{code}/actions/run", { params: { path: { code } } }).then(unwrap);
export const feedbackList = () => client.GET("/api/v1/ops/feedback").then(unwrap);
export const submitFeedback = (body: components["schemas"]["FeedbackCommand"]) =>
  client.POST("/api/v1/ops/feedback", { body }).then(unwrap);
export const handleFeedback = (id: string, action: string, version: number, resolution: string) =>
  client
    .POST("/api/v1/ops/feedback/{id}/actions/{action}", {
      params: { path: { id, action } },
      body: { version, resolution },
    })
    .then(unwrap);
