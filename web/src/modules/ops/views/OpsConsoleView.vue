<script setup lang="ts">
import { computed, ref, watch, onBeforeUnmount } from "vue";
import { feedbackContext, clearFeedbackContext } from "../feedback-context";
import { useQuery, useQueryClient } from "@tanstack/vue-query";
import { useRoute } from "vue-router";
import { useAuthStore } from "@/app/stores/auth";
import {
  opsHealth,
  opsHealthMonitor,
  opsTerminals,
  opsBackups,
  opsJobs,
  opsReleases,
  opsUsage,
  runOpsJob,
  feedbackList,
  submitFeedback,
  handleFeedback,
} from "@/api/ops";
import { uploadFile, downloadFile } from "@/api/client";
import { recentActions } from "@/api/recent-actions";
import type { components } from "@/api/generated/schema";
import { errorMessage } from "@/api/problem";
import { formatDateTime } from "@/utils/date-time";
const auth = useAuthStore();
const route = useRoute();
const cache = useQueryClient();
const tab = ref("feedback");
const error = ref("");
const busy = ref(false);
const description = ref("");
const screenshot = ref<File | undefined>(feedbackContext.value?.screenshot);
watch(feedbackContext, (context) => {
  screenshot.value = context?.screenshot;
});
const screenshotUrl = ref("");
watch(
  screenshot,
  (file) => {
    if (screenshotUrl.value) URL.revokeObjectURL(screenshotUrl.value);
    screenshotUrl.value = file ? URL.createObjectURL(file) : "";
  },
  { immediate: true },
);
onBeforeUnmount(() => {
  if (screenshotUrl.value) URL.revokeObjectURL(screenshotUrl.value);
});
const submitted = ref("");
const permissions = computed(() => auth.user?.permissions ?? []);
const allowed = (permission: string) => permissions.value.includes(permission);
const enabled = (name: string, permission: string) =>
  computed(() => tab.value === name && allowed(permission));
const health = useQuery({
  queryKey: ["ops", "health"],
  queryFn: opsHealth,
  enabled: enabled("health", "ops:health:view"),
  refetchInterval: 30000,
});
// Q-389：后台失败可能仍保留data；所有健康展示统一从实际成功且未暂停的快照读取。
const healthSnapshot = computed(() =>
  allowed("ops:health:view") && health.status.value === "success" && health.fetchStatus.value !== "paused"
    ? health.data.value
    : undefined,
);
// Q-325：展示服务端本次监测点，不把序号作为卷ID，不在客户端判断告警阈值。
const diskMetrics = computed(() => {
  const values = healthSnapshot.value?.metrics ?? {};
  const rows: { point: number; capacity: number; available: number; used: number; percent: number }[] = [];
  for (const name of Object.keys(values)) {
    const match = /^disk\.([1-9]\d*)\.total\.bytes$/.exec(name);
    if (!match) continue;
    const point = Number(match[1]);
    const prefix = `disk.${point}.`;
    const capacity = values[name];
    const available = values[`${prefix}free.bytes`];
    const used = values[`${prefix}used.bytes`];
    const percent = values[`${prefix}used.percent`];
    if (!Number.isSafeInteger(point) || typeof capacity !== "number" || typeof available !== "number" ||
      typeof used !== "number" || typeof percent !== "number" ||
      ![capacity, available, used, percent].every(Number.isFinite) || capacity <= 0 ||
      // hardcode-ok: Q-416：100是百分比数学上界，仅验证服务器指标形状。
      available < 0 || available > capacity || used < 0 || used > capacity || percent < 0 || percent > 100) continue;
    rows.push({ point, capacity, available, used, percent });
  }
  return rows.sort((left, right) => left.point - right.point);
});
// Q-329：仅显示服务器证书指标，页面不推导预警阈值或TLS信任状态。
const certificateSources = [
  { code: "APP_HTTPS", label: "应用 HTTPS" },
  { code: "INTERNAL_PROXY", label: "内网代理" },
  { code: "DMZ_PROXY", label: "DMZ 代理" },
  { code: "INTERMEDIATE_CA", label: "终端中间 CA" },
] as const;
const metricFlag = (value: number | undefined) => value === 0 || value === 1;
const metricTimestamp = (seconds: number | undefined): string | undefined => {
  if (typeof seconds !== "number" || !Number.isSafeInteger(seconds)) return undefined;
  const date = new Date(seconds * 1000);
  return Number.isFinite(date.getTime()) ? date.toISOString() : undefined;
};
const certificateMetrics = computed(() => {
  const values = healthSnapshot.value?.metrics ?? {};
  return certificateSources.map(({ code, label }) => {
    const prefix = `certificate.${code}.`;
    const available = values[`${prefix}available`];
    const warning = values[`${prefix}warning`];
    const recorded = values[`${prefix}notification.recorded`];
    const observed = metricTimestamp(values[`${prefix}observed.epoch.seconds`]);
    const expires = metricTimestamp(values[`${prefix}not-after.epoch.seconds`]);
    const remaining = values[`${prefix}remaining.days`];
    const valid = metricFlag(available) && metricFlag(warning) && metricFlag(recorded) && !!observed &&
      (available === 1
        ? !!expires && typeof remaining === "number" && Number.isFinite(remaining)
        : warning === 1 && values[`${prefix}not-after.epoch.seconds`] === undefined && remaining === undefined);
    return {
      code,
      label,
      status: !valid ? "数据未确认" : available === 0 ? "采样不可用" : warning === 1 ? "到期预警" : "未触发到期预警",
      emphasis: !valid || warning === 1,
      observed: formatDateTime(observed, "采样时间未确认"),
      expires: valid && available === 1 ? formatDateTime(expires, "到期时间未确认") : "到期时间未确认",
      remaining: valid && available === 1 && typeof remaining === "number" ? formatMetricNumber(remaining) : "未确认",
      notification: !metricFlag(recorded) ? "记录未确认" : recorded === 1 ? "最近活动周期已记录" : "最近活动周期未记录",
    };
  });
});
// Q-331：服务器已含误差/有效期分类；浏览器不自行判断阈值或采样过期。
const timeMetrics = computed(() => {
  const values = healthSnapshot.value?.metrics ?? {};
  const status = values["time.status"];
  const available = values["time.available"];
  const warning = values["time.warning"];
  const recorded = values["time.notification.recorded"];
  const threshold = values["time.threshold.seconds"];
  const observed = metricTimestamp(values["time.observed.epoch.seconds"]);
  const offset = values["time.offset.seconds"];
  const roundTrip = values["time.round-trip.seconds"];
  const errorEstimate = values["time.error-estimate.seconds"];
  // hardcode-ok: Q-331/Q-416：0..4是已发布时间状态指标协议码。
  const validStatus = typeof status === "number" && Number.isInteger(status) && status >= 0 && status <= 4;
  // hardcode-ok: Q-331/Q-416：1/2/3是有采样的服务器状态码，不在浏览器重算策略。
  const expectedAvailable = status === 1 || status === 2 || status === 3;
  const valid = validStatus && metricFlag(available) && metricFlag(warning) && metricFlag(recorded) && !!observed &&
    typeof threshold === "number" && Number.isFinite(threshold) && threshold > 0 &&
    available === (expectedAvailable ? 1 : 0) && warning === (status === 1 ? 0 : 1) &&
    (expectedAvailable
      ? typeof offset === "number" && Number.isFinite(offset) &&
        typeof roundTrip === "number" && Number.isFinite(roundTrip) && roundTrip >= 0 &&
        typeof errorEstimate === "number" && Number.isFinite(errorEstimate) && errorEstimate >= 0
      : offset === undefined && roundTrip === undefined && errorEstimate === undefined);
  const labels: Record<number, string> = {
    0: "来源不可用",
    1: "未触发偏差告警",
    2: "偏差告警",
    3: "测量不确定",
    4: "采样已过期",
  };
  return {
    label: "当前应用主机",
    status: valid && typeof status === "number" ? labels[status] ?? "数据未确认" : "数据未确认",
    emphasis: !valid || warning === 1,
    threshold: valid && typeof threshold === "number" ? String(threshold) : "未确认",
    offset: valid && available === 1 && typeof offset === "number" ? String(offset) : "未确认",
    roundTrip: valid && available === 1 && typeof roundTrip === "number" ? String(roundTrip) : "未确认",
    errorEstimate: valid && available === 1 && typeof errorEstimate === "number" ? String(errorEstimate) : "未确认",
    observed: formatDateTime(observed, "采样时间未确认"),
    notification: !metricFlag(recorded) ? "记录未确认" : recorded === 1 ? "最近活动周期已记录" : "最近活动周期未记录",
  };
});
// Q-338：只展示服务器可信消费分类，不在浏览器重算阈值或时间有效性。
const nasMetrics = computed(() => {
  const values = healthSnapshot.value?.metrics ?? {};
  const status = values["nas.status"];
  const available = values["nas.available"];
  const warning = values["nas.warning"];
  const recorded = values["nas.notification.recorded"];
  const threshold = values["nas.threshold.percent"];
  const observedRaw = values["nas.observed.epoch.seconds"];
  const observed = metricTimestamp(observedRaw);
  const capacity = values["nas.capacity.mib"];
  const free = values["nas.free.mib"];
  const used = values["nas.used.mib"];
  const percent = values["nas.used.percent"];
  // hardcode-ok: Q-338/Q-416：0..3是已发布NAS状态指标协议码。
  const validStatus = typeof status === "number" && Number.isInteger(status) && status >= 0 && status <= 3;
  // hardcode-ok: Q-338/Q-416：1/2是有采样的服务器状态码。
  const expectedAvailable = status === 1 || status === 2;
  // hardcode-ok: Q-338/Q-416：100为百分比数学上界，阈值来自服务器。
  const validThreshold = typeof threshold === "number" && Number.isInteger(threshold) && threshold >= 1 && threshold <= 100;
  const absentObservation = threshold === undefined && observedRaw === undefined;
  const valid = validStatus && metricFlag(available) && metricFlag(warning) && metricFlag(recorded) &&
    available === (expectedAvailable ? 1 : 0) && warning === (status === 1 ? 0 : 1) &&
    ((validThreshold && !!observed) || (status === 0 && absentObservation)) &&
    (expectedAvailable
      ? typeof capacity === "number" && Number.isFinite(capacity) && capacity > 0 &&
        typeof free === "number" && Number.isFinite(free) && free >= 0 &&
        typeof used === "number" && Number.isFinite(used) && used >= 0 &&
        // hardcode-ok: Q-338/Q-416：100为实测百分比数学上界，不重算告警。
        typeof percent === "number" && Number.isFinite(percent) && percent >= 0 && percent <= 100
      : capacity === undefined && free === undefined && used === undefined && percent === undefined);
  const labels: Record<number, string> = { 0: "来源不可用", 1: "未触发容量告警", 2: "容量告警", 3: "采样已过期" };
  return {
    label: "当前机保护状态 / 调用者配额",
    status: valid && typeof status === "number" ? labels[status] ?? "数据未确认" : "数据未确认",
    emphasis: !valid || warning === 1,
    threshold: valid && validThreshold ? `${threshold}%` : "未确认",
    capacity: valid && expectedAvailable && typeof capacity === "number" ? formatMetricNumber(capacity) : "未确认",
    free: valid && expectedAvailable && typeof free === "number" ? formatMetricNumber(free) : "未确认",
    used: valid && expectedAvailable && typeof used === "number" ? formatMetricNumber(used) : "未确认",
    percent: valid && expectedAvailable && typeof percent === "number" ? `${formatMetricNumber(percent)}%` : "未确认",
    observed: formatDateTime(valid ? observed : undefined, "采样时间未确认"),
    notification: !metricFlag(recorded) ? "记录未确认" : recorded === 1 ? "最近活动周期已记录" : "最近活动周期未记录",
  };
});
// Q-387：映射服务器安全分类与字段形状，不重算偏差、容量阈值或来源信任。
const remoteHostMetrics = computed(() => {
  const values = healthSnapshot.value?.metrics ?? {};
  return ([{ code: "backup", label: "备用主机" }, { code: "dmz", label: "DMZ 主机" }] as const).map((host) => {
    const prefix = `host.${host.code}.`;
    const source = values[`${prefix}source.available`];
    const warning = values[`${prefix}warning`];
    const recorded = values[`${prefix}notification.recorded`];
    const checked = metricTimestamp(values[`${prefix}checked.epoch.seconds`]);
    const publishedRaw = values[`${prefix}published.epoch.seconds`];
    const published = metricTimestamp(publishedRaw);
    const timeStatus = values[`${prefix}time.status`];
    const timeAvailable = values[`${prefix}time.available`];
    const timeWarning = values[`${prefix}time.warning`];
    const timeThreshold = values[`${prefix}time.threshold.seconds`];
    const timeObservedRaw = values[`${prefix}time.observed.epoch.seconds`];
    const timeObserved = metricTimestamp(timeObservedRaw);
    const offset = values[`${prefix}time.offset.seconds`];
    const roundTrip = values[`${prefix}time.round-trip.seconds`];
    const errorEstimate = values[`${prefix}time.error-estimate.seconds`];
    const diskStatus = values[`${prefix}disk.status`];
    const diskAvailable = values[`${prefix}disk.available`];
    const diskWarning = values[`${prefix}disk.warning`];
    const diskThreshold = values[`${prefix}disk.threshold.percent`];
    const maximumUsed = values[`${prefix}disk.maximum-used.percent`];
    const finite = (value: number | undefined): value is number => typeof value === "number" && Number.isFinite(value);
    // hardcode-ok: Q-381/Q-416：0..4是远程时间指标已发布协议码。
    const knownTime = finite(timeStatus) && Number.isInteger(timeStatus) && timeStatus >= 0 && timeStatus <= 4;
    // hardcode-ok: Q-381/Q-416：0..3是远程磁盘指标已发布协议码。
    const knownDisk = finite(diskStatus) && Number.isInteger(diskStatus) && diskStatus >= 0 && diskStatus <= 3;
    // hardcode-ok: Q-381/Q-416：1/2/3是有采样的服务器时间状态码。
    const timePresent = timeStatus === 1 || timeStatus === 2 || timeStatus === 3;
    // hardcode-ok: Q-381/Q-416：1/2是有采样的服务器磁盘状态码。
    const diskPresent = diskStatus === 1 || diskStatus === 2;
    const valid = metricFlag(source) && metricFlag(warning) && metricFlag(recorded) && !!checked &&
      knownTime && knownDisk && metricFlag(timeAvailable) && metricFlag(timeWarning) && metricFlag(diskAvailable) && metricFlag(diskWarning) &&
      timeAvailable === (timePresent ? 1 : 0) && diskAvailable === (diskPresent ? 1 : 0) &&
      timeWarning === (timeStatus === 1 ? 0 : 1) && diskWarning === (diskStatus === 1 ? 0 : 1) &&
      warning === (timeWarning === 1 || diskWarning === 1 ? 1 : 0) &&
      (source === 1
        ? !!published && !!timeObserved && finite(timeThreshold) && timeThreshold > 0 &&
          // hardcode-ok: Q-381/Q-416：100为百分比数学上界，告警阈值来自服务器。
          finite(diskThreshold) && Number.isInteger(diskThreshold) && diskThreshold >= 1 && diskThreshold <= 100
        : timeStatus === 0 && diskStatus === 0 && publishedRaw === undefined && timeObservedRaw === undefined &&
          timeThreshold === undefined && diskThreshold === undefined) &&
      (timePresent ? finite(offset) && finite(roundTrip) && roundTrip >= 0 && finite(errorEstimate) && errorEstimate >= 0
        : offset === undefined && roundTrip === undefined && errorEstimate === undefined) &&
      // hardcode-ok: Q-381/Q-416：100为实测百分比数学上界，不在浏览器判定告警。
      (diskPresent ? finite(maximumUsed) && maximumUsed >= 0 && maximumUsed <= 100 : maximumUsed === undefined);
    const timeLabels: Record<number, string> = { 0: "来源不可用", 1: "未触发偏差告警", 2: "偏差告警", 3: "测量不确定", 4: "采样已过期" };
    const diskLabels: Record<number, string> = { 0: "来源不可用", 1: "未触发容量告警", 2: "容量告警", 3: "采样已过期" };
    return {
      code: host.code,
      label: host.label,
      source: valid ? (source === 1 ? "本次已取得受信发布" : "本次未取得受信来源") : "数据未确认",
      timeStatus: valid && knownTime ? timeLabels[timeStatus] ?? "数据未确认" : "数据未确认",
      diskStatus: valid && knownDisk ? diskLabels[diskStatus] ?? "数据未确认" : "数据未确认",
      timeEmphasis: !valid || timeWarning === 1,
      diskEmphasis: !valid || diskWarning === 1,
      timeThreshold: valid && finite(timeThreshold) ? String(timeThreshold) : "未确认",
      offset: valid && timePresent && finite(offset) ? String(offset) : "未确认",
      roundTrip: valid && timePresent && finite(roundTrip) ? String(roundTrip) : "未确认",
      errorEstimate: valid && timePresent && finite(errorEstimate) ? String(errorEstimate) : "未确认",
      diskThreshold: valid && finite(diskThreshold) ? `${diskThreshold}%` : "未确认",
      maximumUsed: valid && diskPresent && finite(maximumUsed) ? `${formatMetricNumber(maximumUsed)}%` : "未确认",
      checked: formatDateTime(valid ? checked : undefined, "检查时间未确认"),
      published: formatDateTime(valid ? published : undefined, "发布时间未确认"),
      timeObserved: formatDateTime(valid ? timeObserved : undefined, "采样时间未确认"),
      notification: !valid ? "记录未确认" : recorded === 1 ? "最近活动周期已记录" : "最近活动周期未记录",
    };
  });
});
const otherMetrics = computed(() =>
  Object.entries(healthSnapshot.value?.metrics ?? {})
    .filter(([name]) => !name.startsWith("certificate.") && !name.startsWith("time.") && !name.startsWith("nas.") && !name.startsWith("host.") && !/^disk\.[1-9]\d*\.(?:free\.bytes|total\.bytes|used\.bytes|used\.percent)$/.test(name))
    .map(([name, value]) => ({ name, value })),
);
const formatMetricNumber = (value: number) =>
  new Intl.NumberFormat("zh-CN", { maximumFractionDigits: 2 }).format(value);
const monitor = useQuery({
  queryKey: ["ops", "health-monitor"],
  queryFn: opsHealthMonitor,
  enabled: enabled("health", "ops:health:view"),
  refetchInterval: 30000,
});
// Q-389：任务状态独立约束，不以另一接口成功覆盖本接口错误或暂停。
const monitorSnapshot = computed(() =>
  allowed("ops:health:view") && monitor.status.value === "success" && monitor.fetchStatus.value !== "paused"
    ? monitor.data.value
    : undefined,
);
// Q-332：UP只说明服务存活；监测告警由服务器alarmRequired决定，缺字段不报正常。
const monitorStatus = (status?: string, alarmRequired?: boolean) =>
  status === "UP"
    ? alarmRequired === true ? "服务存活（监测告警）" : alarmRequired === false ? "服务存活" : "服务存活（告警状态未确认）"
    :
  (
    ({
      DOWN: "异常",
      MONITOR_FAILED: "监控失败",
      UNRESOLVED_MAINTENANCE: "维护未收口",
      SKIPPED_MAINTENANCE: "维护期间跳过",
      STALE: "状态已过期",
      UNAVAILABLE: "可信状态不可用",
    }) as Record<string, string>
  )[status ?? ""] ?? "未知状态";
const terminals = useQuery({
  queryKey: ["ops", "terminals"],
  queryFn: opsTerminals,
  enabled: enabled("terminals", "ops:device:manage"),
  refetchInterval: 30000,
});
const terminalKind = (kind?: string) =>
  (({ EX_PAD: "防爆平板", EX_PHONE: "防爆手机", PHONE: "普通手机" }) as Record<string, string>)[
    kind ?? ""
  ] ??
  kind ??
  "未知类型";
const terminalStatus = (status?: string) =>
  (
    ({
      PENDING_ENROLL: "待注册",
      ACTIVE: "已注册",
      DISABLED: "停用",
      WIPE_PENDING: "待清除",
      WIPED: "已清除",
    }) as Record<string, string>
  )[status ?? ""] ??
  status ??
  "未知状态";
const backups = useQuery({
  queryKey: ["ops", "backups"],
  queryFn: opsBackups,
  enabled: enabled("backups", "ops:backup:view"),
  refetchInterval: 30000,
});
const jobs = useQuery({
  queryKey: ["ops", "jobs"],
  queryFn: opsJobs,
  enabled: enabled("jobs", "ops:job:view"),
});
const releases = useQuery({
  queryKey: ["ops", "releases"],
  queryFn: opsReleases,
  enabled: enabled("releases", "ops:health:view"),
});
const feedback = useQuery({
  queryKey: ["ops", "feedback"],
  queryFn: feedbackList,
  enabled: enabled("feedback", "ops:feedback:handle"),
});
const period = ref<string[]>([]);
const interval = ref({ from: "", to: "" });
const usage = useQuery({
  queryKey: computed(() => ["ops", "usage", interval.value]),
  queryFn: () => opsUsage(interval.value.from, interval.value.to),
  enabled: computed(
    () =>
      tab.value === "usage" &&
      allowed("ops:usage:view") &&
      Boolean(interval.value.from && interval.value.to),
  ),
});
const queryError = computed(
  () =>
    ({
      health: health.error.value,
      backups: backups.error.value,
      jobs: jobs.error.value,
      releases: releases.error.value,
      feedback: feedback.error.value,
      usage: usage.error.value,
    })[tab.value as "health"],
);
const chosen = ref<components["schemas"]["FeedbackView"]>();
const resolution = ref("");
async function execute(action: () => Promise<void>): Promise<void> {
  error.value = "";
  busy.value = true;
  try {
    await action();
  } catch (failure) {
    error.value = errorMessage(failure);
  } finally {
    busy.value = false;
  }
}
function refresh(): void {
  void cache.invalidateQueries({ queryKey: ["ops"] });
}
function fileSelected(event: Event): void {
  screenshot.value = (event.target as HTMLInputElement).files?.[0];
}
function removeScreenshot(): void {
  screenshot.value = undefined;
  if (feedbackContext.value)
    feedbackContext.value = { ...feedbackContext.value, screenshot: undefined };
}
function send(): void {
  void execute(async () => {
    const file = screenshot.value ? await uploadFile(screenshot.value, "PHOTO") : undefined;
    const value = await submitFeedback({
      channel: "WEB",
      route: feedbackContext.value?.route ?? route.path,
      appVersion: feedbackContext.value?.appVersion ?? __APP_VERSION__,
      description: description.value,
      screenshotFileId: file?.id,
      clientLog: [...(feedbackContext.value?.clientLog ?? recentActions())],
    });
    submitted.value = value.id ?? "";
    description.value = "";
    screenshot.value = undefined;
    clearFeedbackContext();
    refresh();
  });
}
function run(code?: string): void {
  if (code)
    void execute(async () => {
      await runOpsJob(code);
      await cache.invalidateQueries({ queryKey: ["ops", "jobs"] });
    });
}
function handle(action?: string): void {
  if (action && chosen.value?.id)
    void execute(async () => {
      chosen.value = await handleFeedback(
        chosen.value!.id!,
        action,
        chosen.value!.version ?? 0,
        resolution.value,
      );
      refresh();
    });
}
function inspect(value: components["schemas"]["FeedbackView"]): void {
  chosen.value = value;
  resolution.value = value.resolution ?? "";
}
function selectPeriod(): void {
  if (period.value?.[0] && period.value?.[1])
    interval.value = {
      from: new Date(`${period.value[0]}T00:00:00`).toISOString(),
      to: new Date(`${period.value[1]}T00:00:00`).toISOString(),
    };
}
function downloadScreenshot(id: string): void {
  void execute(() => downloadFile(`/api/v1/file/files/${id}/content`, "feedback-screenshot"));
}
</script>
<template>
  <section
    class="tool-page"
    data-page-code="ops"
  >
    <header class="tool-heading">
      <h1 class="page-heading">
        运维与反馈
      </h1>
      <el-button
        :disabled="busy"
        @click="refresh"
      >
        刷新
      </el-button>
    </header>
    <el-alert
      v-if="error || queryError"
      type="error"
      :closable="false"
      :title="error || errorMessage(queryError)"
    />
    <el-tabs v-model="tab">
      <el-tab-pane
        v-if="allowed('ops:health:view')"
        label="系统健康"
        name="health"
      >
        <section aria-label="健康任务状态">
          <h2>健康任务</h2>
          <p
            v-if="monitor.fetchStatus.value === 'paused'"
            role="alert"
          >
            可信任务状态读取已暂停，当前结果未确认。
          </p>
          <p v-else-if="monitor.isPending.value">
            正在读取可信任务状态。
          </p>
          <p
            v-else-if="monitor.error.value"
            role="alert"
          >
            {{ errorMessage(monitor.error.value) }}
          </p>
          <template v-else-if="monitorSnapshot">
            <p
              v-if="monitor.isFetching.value"
              role="status"
            >
              正在更新可信任务状态，以下为上次成功读取记录。
            </p>
            <el-alert
              v-if="monitorSnapshot.alarmRequired || monitorSnapshot.restartBlocked"
              type="warning"
              :closable="false"
              title="健康监测告警、状态不可用或自动重启已封锁，请核对现场。"
            />
            <dl class="tool-summary">
              <div>
                <dt>任务状态</dt>
                <dd>{{ monitorStatus(monitorSnapshot.status, monitorSnapshot.alarmRequired) }}</dd>
              </div>
              <div>
                <dt>观察时间</dt>
                <dd>{{ formatDateTime(monitorSnapshot.observedAt, "无可信记录") }}</dd>
              </div>
              <div>
                <dt>连续失败</dt>
                <dd>
                  {{
                    monitorSnapshot.observedAt
                      ? monitorSnapshot.consecutiveFailures
                      : "无可信记录"
                  }}
                </dd>
              </div>
              <div>
                <dt>重启尝试</dt>
                <dd>
                  {{
                    !monitorSnapshot.observedAt
                      ? "无可信记录"
                      : monitorSnapshot.restartAttempted
                        ? "已尝试"
                        : "未尝试"
                  }}
                </dd>
              </div>
              <div>
                <dt>重启后探针</dt>
                <dd>
                  {{
                    !monitorSnapshot.observedAt
                      ? "无可信记录"
                      : monitorSnapshot.restartSucceeded
                        ? "已确认恢复"
                        : "未确认恢复"
                  }}
                </dd>
              </div>
              <div>
                <dt>自动重启</dt>
                <dd>
                  {{
                    !monitorSnapshot.observedAt
                      ? "无可信记录"
                      : monitorSnapshot.restartBlocked
                        ? "最近记录已封锁"
                        : "最近记录未封锁"
                  }}
                </dd>
              </div>
              <div>
                <dt>站内告警记录</dt>
                <dd>{{ monitorSnapshot.notificationRecorded ? "已提交" : "尚未提交" }}</dd>
              </div>
            </dl>
            <p>
              重启字段来自最近可信记录，过期记录不能代表当前状态。站内告警记录不代表推送送达；后端停止时无法投递，外部提醒尚未配置。
            </p>
          </template>
          <p v-else>
            尚未取得可信任务状态，当前结果未确认。
          </p>
        </section>
        <p
          v-if="health.fetchStatus.value === 'paused'"
          role="alert"
        >
          系统健康读取已暂停，当前结果未确认。
        </p>
        <p
          v-else-if="health.isPending.value"
          role="status"
        >
          正在读取系统健康记录。
        </p>
        <p
          v-else-if="health.error.value"
          role="alert"
        >
          系统健康读取失败，当前结果未确认。{{ errorMessage(health.error.value) }}
        </p>
        <p v-else-if="!healthSnapshot">
          尚未取得系统健康记录，当前结果未确认。
        </p>
        <template v-if="healthSnapshot">
          <p
            v-if="health.isFetching.value"
            role="status"
          >
            正在更新系统健康，以下为上次成功读取记录。
          </p>
          <dl class="tool-summary">
            <div>
              <dt>服务</dt>
              <dd>{{ healthSnapshot.status }}</dd>
            </div>
            <div>
              <dt>采样时间</dt>
              <dd>{{ formatDateTime(healthSnapshot.observedAt, "无记录") }}</dd>
            </div>
          </dl>
          <el-table :data="otherMetrics">
            <el-table-column
              prop="name"
              label="指标"
            /><el-table-column
              prop="value"
              label="值"
              align="right"
            />
          </el-table>
          <section aria-label="应用磁盘实时指标">
            <h2>磁盘监测点</h2>
            <p>显示应用已注册且当前可用的磁盘指标；序号仅用于本次采样。可用空间按服务运行身份计算。</p>
            <p v-if="diskMetrics.length === 0">
              尚未取得可用磁盘指标，请核对监测配置。磁盘检查结果未确认。
            </p>
            <el-table
              v-else
              :data="diskMetrics"
              row-key="point"
            >
              <el-table-column
                prop="point"
                label="当前监测点"
                width="110"
              />
              <el-table-column
                label="总字节"
                align="right"
              >
                <template #default="scope">
                  {{ formatMetricNumber(scope.row.capacity) }}
                </template>
              </el-table-column>
              <el-table-column
                label="当前身份可用字节"
                align="right"
              >
                <template #default="scope">
                  {{ formatMetricNumber(scope.row.available) }}
                </template>
              </el-table-column>
              <el-table-column
                label="当前身份不可用字节"
                align="right"
              >
                <template #default="scope">
                  {{ formatMetricNumber(scope.row.used) }}
                </template>
              </el-table-column>
              <el-table-column
                label="当前身份不可用比例"
                align="right"
              >
                <template #default="scope">
                  {{ formatMetricNumber(scope.row.percent) }}%
                </template>
              </el-table-column>
            </el-table>
          </section>
          <section aria-label="厂内时间偏差监测">
            <h2>时间偏差监测</h2>
            <p>当前应用主机相对指定厂内时间来源的单次估计；服务器按配置和测量误差判定。此处不代表系统同步或安全时间验证，备用与 DMZ 主机须分别核对。</p>
            <el-table :data="[timeMetrics]">
              <el-table-column
                prop="label"
                label="监测主机"
              />
              <el-table-column label="监测结果">
                <template #default="scope">
                  <strong v-if="scope.row.emphasis">{{ scope.row.status }}</strong>
                  <span v-else>{{ scope.row.status }}</span>
                </template>
              </el-table-column>
              <el-table-column
                prop="threshold"
                label="配置阈值（秒）"
                align="right"
              />
              <el-table-column
                prop="offset"
                label="偏差估计（秒）"
                align="right"
              />
              <el-table-column
                prop="roundTrip"
                label="往返时间（秒）"
                align="right"
              />
              <el-table-column
                prop="errorEstimate"
                label="误差估计（秒）"
                align="right"
              />
              <el-table-column
                prop="observed"
                label="采样时间"
              />
              <el-table-column
                prop="notification"
                label="站内通知记录"
              />
            </el-table>
            <p>来源不可用、过期或测量不确定均不报告正常。通知列只是最近活动周期的站内记录，不代表本次或外部提醒送达。</p>
          </section>
          <section aria-label="独立主机可信时间与容量监测">
            <h2>备用与 DMZ 主机监测</h2>
            <p>显示本次受信发布的服务器分类。来源已取得仍可能过期或异常；这里不代表三机系统同步或部署验收。</p>
            <el-table
              :data="remoteHostMetrics"
              row-key="code"
            >
              <el-table-column
                prop="label"
                label="监测主机"
              />
              <el-table-column
                prop="source"
                label="本次来源"
              />
              <el-table-column label="时间监测结果">
                <template #default="scope">
                  <strong v-if="scope.row.timeEmphasis">{{ scope.row.timeStatus }}</strong>
                  <span v-else>{{ scope.row.timeStatus }}</span>
                </template>
              </el-table-column>
              <el-table-column
                prop="timeThreshold"
                label="配置阈值（秒）"
                align="right"
              />
              <el-table-column
                prop="offset"
                label="偏差估计（秒）"
                align="right"
              />
              <el-table-column
                prop="roundTrip"
                label="往返时间（秒）"
                align="right"
              />
              <el-table-column
                prop="errorEstimate"
                label="误差估计（秒）"
                align="right"
              />
              <el-table-column
                prop="timeObserved"
                label="时间采样时刻"
              />
            </el-table>
            <el-table
              :data="remoteHostMetrics"
              row-key="code"
            >
              <el-table-column
                prop="label"
                label="监测主机"
              />
              <el-table-column label="容量监测结果">
                <template #default="scope">
                  <strong v-if="scope.row.diskEmphasis">{{ scope.row.diskStatus }}</strong>
                  <span v-else>{{ scope.row.diskStatus }}</span>
                </template>
              </el-table-column>
              <el-table-column
                prop="diskThreshold"
                label="配置阈值"
                align="right"
              />
              <el-table-column
                prop="maximumUsed"
                label="最大不可用比例"
                align="right"
              />
              <el-table-column
                prop="published"
                label="主机发布时间"
              />
              <el-table-column
                prop="checked"
                label="本平台检查时间"
              />
              <el-table-column
                prop="notification"
                label="平台站内通知记录"
              />
            </el-table>
            <p>缺失、不可用和过期不报告正常，也不补零测量值。平台通知记录不是主机提醒或实际送达证明。</p>
          </section>
          <section aria-label="NAS保护状态容量监测">
            <h2>NAS容量监测</h2>
            <p>显示当前机独立任务的保护状态，容量为任务调用者配额视图的近似 MiB。不同共享或账号不合计；备用与 DMZ 主机磁盘摘要见独立主机监测，不作为 NAS 共享容量。</p>
            <el-table :data="[nasMetrics]">
              <el-table-column
                prop="label"
                label="来源视图"
              />
              <el-table-column label="监测结果">
                <template #default="scope">
                  <strong v-if="scope.row.emphasis">{{ scope.row.status }}</strong>
                  <span v-else>{{ scope.row.status }}</span>
                </template>
              </el-table-column>
              <el-table-column
                prop="threshold"
                label="保护任务阈值"
                align="right"
              />
              <el-table-column
                prop="capacity"
                label="调用者容量（MiB）"
                align="right"
              />
              <el-table-column
                prop="free"
                label="调用者可用（MiB）"
                align="right"
              />
              <el-table-column
                prop="used"
                label="调用者不可用（MiB）"
                align="right"
              />
              <el-table-column
                prop="percent"
                label="调用者不可用比例"
                align="right"
              />
              <el-table-column
                prop="observed"
                label="采样时间"
              />
              <el-table-column
                prop="notification"
                label="站内通知记录"
              />
            </el-table>
            <p>缺失、不可用或过期均不报告正常。通知列只代表最近活动周期站内记录，人员及外部提醒送达仍须另行核对。</p>
          </section>
          <section aria-label="证书有效期监控">
            <h2>证书有效期</h2>
            <p>显示服务器公有证书和中间 CA 的本次采样，预警由服务器配置判断；采样不代表实际 TLS 握手或信任验证。</p>
            <el-table
              :data="certificateMetrics"
              row-key="code"
            >
              <el-table-column
                prop="label"
                label="来源"
              />
              <el-table-column label="监测结果">
                <template #default="scope">
                  <strong v-if="scope.row.emphasis">{{ scope.row.status }}</strong>
                  <span v-else>{{ scope.row.status }}</span>
                </template>
              </el-table-column>
              <el-table-column
                prop="expires"
                label="到期时间"
              />
              <el-table-column
                prop="remaining"
                label="剩余天数"
                align="right"
              />
              <el-table-column
                prop="observed"
                label="采样时间"
              />
              <el-table-column
                prop="notification"
                label="站内通知记录"
              />
            </el-table>
            <p>通知列表示最近活动告警周期的站内记录，与本次采样可能不同步，不代表本次投递、App 或外部提醒已送达。</p>
          </section>
          <h2>存储卷</h2>
          <el-table :data="healthSnapshot.storage?.volumes ?? []">
            <el-table-column
              prop="code"
              label="卷"
            /><el-table-column
              prop="status"
              label="状态"
            /><el-table-column
              prop="usedBytes"
              label="已用字节"
              align="right"
            /><el-table-column
              prop="freeBytes"
              label="可用字节"
              align="right"
            /><el-table-column
              prop="estimatedFullAt"
              label="预计用满"
            />
          </el-table>
          <h2>集成</h2>
          <el-table :data="healthSnapshot.integrations ?? []">
            <el-table-column
              prop="name"
              label="集成"
            /><el-table-column
              prop="status"
              label="状态"
            /><el-table-column
              prop="consecutiveFailures"
              label="连续失败"
              align="right"
            /><el-table-column
              prop="lastSuccessAt"
              label="最近成功"
            />
          </el-table>
          <h2>模块</h2>
          <el-table :data="healthSnapshot.modules ?? []">
            <el-table-column
              prop="name"
              label="模块"
            /><el-table-column label="状态">
              <template #default="scope">
                {{ scope.row.enabled ? "启用" : "停用" }}
              </template>
            </el-table-column>
          </el-table>
        </template>
      </el-tab-pane>
      <el-tab-pane
        v-if="allowed('ops:device:manage')"
        label="终端"
        name="terminals"
      >
        <p v-if="terminals.isPending.value">
          正在读取终端登记记录。
        </p>
        <p
          v-else-if="terminals.error.value"
          role="alert"
        >
          {{ errorMessage(terminals.error.value) }}
        </p>
        <template v-else-if="terminals.data.value">
          <el-empty
            v-if="terminals.data.value.length === 0"
            description="尚无登记终端"
          />
          <el-table
            v-else
            :data="terminals.data.value"
          >
            <el-table-column
              prop="deviceNo"
              label="终端编号"
              min-width="150"
            />
            <el-table-column
              prop="name"
              label="名称"
              min-width="150"
            />
            <el-table-column
              label="类型"
              min-width="100"
            >
              <template #default="{ row }">
                {{ terminalKind(row.deviceKind) }}
              </template>
            </el-table-column>
            <el-table-column
              label="模式"
              min-width="90"
            >
              <template #default="{ row }">
                {{
                  row.mode === "SHARED" ? "共用" : row.mode === "PERSONAL" ? "个人" : row.mode
                }}
              </template>
            </el-table-column>
            <el-table-column
              prop="model"
              label="型号"
              min-width="120"
            />
            <el-table-column
              prop="androidVersion"
              label="Android版本"
              min-width="120"
            />
            <el-table-column
              prop="appVersion"
              label="App版本"
              min-width="100"
            />
            <el-table-column
              label="状态"
              min-width="100"
            >
              <template #default="{ row }">
                {{ terminalStatus(row.status) }}
              </template>
            </el-table-column>
            <el-table-column
              label="最后在线"
              min-width="170"
            >
              <template #default="{ row }">
                {{
                  formatDateTime(row.lastSeenAt, "无记录")
                }}
              </template>
            </el-table-column>
            <el-table-column
              label="最后同步"
              min-width="170"
            >
              <template #default="{ row }">
                {{
                  formatDateTime(row.lastSyncAt, "无记录")
                }}
              </template>
            </el-table-column>
          </el-table>
          <p>最后在线与同步时间来自服务器记录；登记状态不表示终端当前在线。</p>
        </template>
      </el-tab-pane>
      <el-tab-pane
        v-if="allowed('ops:backup:view')"
        label="备份"
        name="backups"
      >
        <template v-if="backups.data.value">
          <el-alert
            v-if="backups.data.value.state?.overdue"
            type="warning"
            :closable="false"
            title="数据库成功备份超过配置时限"
          />
          <dl class="tool-summary">
            <div>
              <dt>最近数据库成功状态</dt>
              <dd>{{ backups.data.value.state?.lastSuccess ?? "未记录成功" }}</dd>
            </div>
            <div>
              <dt>最长间隔（分钟）</dt>
              <dd>{{ backups.data.value.state?.thresholdMinutes }}</dd>
            </div>
          </dl>
          <el-table :data="backups.data.value.runs ?? []">
            <el-table-column
              prop="kind"
              label="类型"
            /><el-table-column
              prop="finishedAt"
              label="完成时间"
            /><el-table-column
              prop="status"
              label="状态"
            /><el-table-column
              prop="sizeBytes"
              label="字节"
              align="right"
            /><el-table-column
              prop="message"
              label="结果摘要"
            />
          </el-table>
        </template>
      </el-tab-pane>
      <el-tab-pane
        v-if="allowed('ops:job:view')"
        label="定时任务"
        name="jobs"
      >
        <el-table :data="jobs.data.value ?? []">
          <el-table-column
            prop="code"
            label="任务"
            min-width="220"
          /><el-table-column
            prop="ownerModule"
            label="模块"
            width="100"
          /><el-table-column label="最近执行">
            <template #default="scope">
              {{ scope.row.recentExecutions?.[0]?.status ?? "—" }} ·
              {{ scope.row.recentExecutions?.[0]?.startedAt ?? "—" }}
            </template>
          </el-table-column><el-table-column
            label="操作"
            width="130"
          >
            <template #default="scope">
              <el-button
                v-if="scope.row.availableActions?.includes('run')"
                :disabled="busy"
                @click="run(scope.row.code)"
              >
                手动执行
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
      <el-tab-pane
        v-if="allowed('ops:health:view')"
        label="版本"
        name="releases"
      >
        <el-table :data="releases.data.value ?? []">
          <el-table-column
            prop="releaseVersion"
            label="发布版本"
          /><el-table-column
            prop="previousVersion"
            label="上次版本"
          /><el-table-column
            prop="buildTime"
            label="构建时间"
          /><el-table-column
            prop="firstStartedAt"
            label="首次启动"
          /><el-table-column
            prop="gitCommit"
            label="提交"
          />
        </el-table>
      </el-tab-pane>
      <el-tab-pane
        v-if="allowed('ops:usage:view')"
        label="使用情况"
        name="usage"
      >
        <div class="tool-toolbar">
          <el-date-picker
            v-model="period"
            type="daterange"
            value-format="YYYY-MM-DD"
            start-placeholder="开始日期（含）"
            end-placeholder="结束日期（不含）"
          /><el-button @click="selectPeriod">
            查询
          </el-button>
        </div>
        <template v-if="usage.data.value">
          <dl class="tool-summary">
            <div>
              <dt>当前有效账号</dt>
              <dd>{{ usage.data.value.login?.activeUsers }}</dd>
            </div>
            <div>
              <dt>窗口内登录账号</dt>
              <dd>{{ usage.data.value.login?.loggedInUsers }}</dd>
            </div>
            <div>
              <dt>登录率</dt>
              <dd>
                {{
                  usage.data.value.login?.loginRate == null
                    ? "—"
                    : `${(usage.data.value.login.loginRate * 100).toFixed(1)}%`
                }}
              </dd>
            </div>
          </dl>
          <el-table :data="usage.data.value.operations ?? []">
            <el-table-column
              prop="moduleCode"
              label="模块"
            /><el-table-column
              prop="action"
              label="已审计操作"
            /><el-table-column
              prop="count"
              label="次数"
              align="right"
            />
          </el-table><el-table :data="usage.data.value.businessMetrics ?? []">
            <el-table-column
              prop="code"
              label="业务指标"
            /><el-table-column label="结果">
              <template #default="scope">
                {{ scope.row.available ? scope.row.value : "提供方不可用" }}
              </template>
            </el-table-column>
          </el-table>
        </template>
      </el-tab-pane>
      <el-tab-pane
        label="问题反馈"
        name="feedback"
      >
        <el-form
          label-position="top"
          class="tool-form"
        >
          <el-form-item label="问题描述">
            <el-input
              v-model="description"
              type="textarea"
              :rows="5"
              :maxlength="10000"
              show-word-limit
            />
          </el-form-item><el-form-item label="截图">
            <img
              v-if="screenshotUrl"
              :src="screenshotUrl"
              alt="待提交的问题截图"
              style="max-width: 100%; max-height: 240px; object-fit: contain"
            >
            <el-button
              v-if="screenshot"
              @click="removeScreenshot"
            >
              移除截图
            </el-button>
            <input
              type="file"
              accept="image/png,image/jpeg,image/webp"
              aria-label="问题截图"
              @change="fileSelected"
            >
          </el-form-item><el-button
            type="primary"
            :loading="busy"
            :disabled="!description.trim()"
            @click="send"
          >
            提交反馈
          </el-button>
        </el-form>
        <p
          v-if="submitted"
          class="font-mono"
        >
          已提交 {{ submitted }}
        </p>
        <template v-if="allowed('ops:feedback:handle')">
          <h2>反馈处理</h2>
          <el-table
            :data="feedback.data.value ?? []"
            @row-click="inspect"
          >
            <el-table-column
              prop="createdAt"
              label="提交时间"
            /><el-table-column
              prop="route"
              label="页面"
            /><el-table-column
              prop="status"
              label="状态"
            /><el-table-column
              prop="description"
              label="描述"
              show-overflow-tooltip
            />
          </el-table>
        </template>
      </el-tab-pane>
    </el-tabs>
    <el-dialog
      :model-value="Boolean(chosen)"
      title="处理反馈"
      width="min(680px, 94vw)"
      @close="chosen = undefined"
    >
      <template v-if="chosen">
        <p class="feedback-description">
          {{ chosen.description }}
        </p>
        <p class="font-mono">
          {{ chosen.channel }} · {{ chosen.route }}
        </p>
        <el-button
          v-if="chosen.screenshotFileId"
          @click="downloadScreenshot(chosen.screenshotFileId)"
        >
          下载截图
        </el-button><el-input
          v-model="resolution"
          type="textarea"
          :rows="4"
          :maxlength="3000"
          show-word-limit
          aria-label="处理结论"
        />
        <div class="tool-toolbar">
          <el-button
            v-for="action in chosen.availableActions"
            :key="action.code"
            :loading="busy"
            @click="handle(action.code)"
          >
            {{ action.label }}
          </el-button>
        </div>
      </template>
    </el-dialog>
  </section>
</template>
<style scoped>
h2 {
  font-size: 18px;
  margin: 24px 0 12px;
}
.feedback-description {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.el-textarea {
  margin: 14px 0;
}
</style>
