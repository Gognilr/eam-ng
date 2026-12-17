import { client } from "./client";

function version(value: unknown): string | undefined {
  return typeof value === "string" && /^[a-zA-Z0-9_.+-]{1,20}$/.test(value) ? value : undefined;
}
function time(value: unknown): string | undefined {
  if (typeof value !== "string") return undefined;
  const at = Date.parse(value);
  return Number.isFinite(at) ? new Date(at).toISOString() : undefined;
}

export async function getReleaseHistory(signal: AbortSignal) {
  const result = await client.GET("/api/v1/ops/releases", { signal, cache: "no-store" });
  if (!result.response.ok || !Array.isArray(result.data)) throw new Error("未能读取发布历史。");
  return result.data.map((record) => ({
    releaseVersion: version(record?.releaseVersion),
    previousVersion: version(record?.previousVersion),
    gitCommit: typeof record?.gitCommit === "string" && /^[0-9a-fA-F]{7,40}$/.test(record.gitCommit)
      ? record.gitCommit : undefined,
    buildTime: time(record?.buildTime),
    firstStartedAt: time(record?.firstStartedAt),
  }));
}

export async function getMigrationEvidence(signal: AbortSignal) {
  const result = await client.GET("/api/v1/ops/migrations", { signal, cache: "no-store" });
  const snapshot = result.data;
  if (!result.response.ok || typeof snapshot?.validationSuccessful !== "boolean"
    || !Array.isArray(snapshot.migrations) || !snapshot.migrations.every((item) => typeof item?.success === "boolean")) {
    throw new Error("未能取得启动迁移快照。");
  }
  const applied = snapshot.migrations.filter((item) => item.success).length;
  // 只返回启动证据摘要，不把脚本、checksum 或错误正文交给缓存。
  return {
    artifactVersion: version(snapshot.artifactVersion),
    passed: snapshot.validationSuccessful && applied === snapshot.migrations.length,
    applied,
  };
}
