type QueryStatus = "pending" | "error" | "success";
type FetchStatus = "idle" | "fetching" | "paused";

// 05 接口失败与重试：只有成功读取，才允许把空列表呈现为没有消息。
export function messageListState(status: QueryStatus, fetchStatus: FetchStatus) {
  if (fetchStatus === "paused") return "offline";
  if (status === "error") return "failed";
  return status === "success" ? "ready" : "loading";
}
