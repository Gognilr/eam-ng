<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from "vue";
import { onlineManager, useQuery } from "@tanstack/vue-query";
import type { components } from "@/api/generated/schema";
import { opsBackups } from "@/api/ops";
import { formatDateTime } from "@/utils/date-time";

const props = defineProps<{ actorId: string }>();
const online = ref(onlineManager.isOnline() && navigator.onLine);
const stopWatchingOnline = onlineManager.subscribe((value) => { online.value = value; });
onBeforeUnmount(stopWatchingOnline);
const query = useQuery({
  queryKey: computed(() => ["ops", "backups", props.actorId]),
  queryFn: ({ signal }) => opsBackups(signal),
  refetchOnMount: "always",
  refetchInterval: 30000,
  gcTime: 0,
});
const evidence = computed(() =>
  online.value && query.isSuccess.value && !query.isFetching.value && !query.isPaused.value
    ? query.data.value : undefined,
);
const backupState = computed(() => evidence.value?.state);
// Q-639 计划核对来自服务端全库查证，最近一页只用于展示启动记录。
const dailyProof = computed(() => {
  const state = backupState.value;
  const proof = state?.dailyFull;
  if (!proof || !state?.evaluatedDay || proof.plannedDay !== state.evaluatedDay
    || !proof.runId || !proof.backupId || !proof.backupManifestSha256
    || !/^[0-9a-f]{64}$/.test(proof.backupManifestSha256)
    || !proof.finishedAt || !state.lastSuccess
    || !(Date.parse(proof.finishedAt) <= Date.parse(state.lastSuccess))) return undefined;
  return proof;
});
const reportDay = computed(() => {
  const at = evidence.value?.reportedAt;
  return at && Number.isFinite(Date.parse(at)) ? formatDateTime(at).split(" ")[0] : undefined;
});
const dailyFull = computed(() => (evidence.value?.runs ?? []).filter((run) =>
  run.kind === "DB_FULL" && run.startedAt && formatDateTime(run.startedAt).split(" ")[0] === reportDay.value,
));
// 服从服务器 startedAt DESC、id DESC 和最近 100 条记录的边界，不挑最近成功覆盖最新失败。
const latestRestore = computed(() => evidence.value?.runs?.find((run) => run.kind === "RESTORE_TEST"));
const latestOnline = computed(() => evidence.value?.runs?.find((run) =>
  run.kind === "FILES" && /^online-files-[0-9]{4}$/.test(run.target ?? "")));
function scopeLabel(run: components["schemas"]["BackupRunView"]) {
  if (run.status !== "OK") return statusLabel(run.status);
  const message = run.message ?? "";
  if (run.kind === "FILES" && /^在线文件 [0-9]{4} 年 · \d+ 个分类 · \d+ 个文件$/.test(message)
    && run.target === "online-files-" + message.slice(5, 9)) return message;
  if (run.kind === "RESTORE_TEST" && /^结构核验 \d{8}-\d{4}-(full|incr) · \d+ 份备份$/.test(message)) return message;
  return "仅有任务报告，依据待核";
}
const kindLabels: Readonly<Record<string, string>> = {
  DB_FULL: "数据库全量备份",
  DB_INCR: "数据库增量备份",
  WAL_ARCHIVE: "日志归档",
  FILES: "文件备份",
  RESTORE_TEST: "恢复演练",
};
function statusLabel(status?: string): string {
  return status === "OK" ? "成功" : status === "FAILED" ? "失败" : "未确认";
}
function reportStatus(run: components["schemas"]["BackupRunView"]): string {
  if (run.kind === "RESTORE_TEST" || (run.kind === "FILES" && run.target?.startsWith("online-files-"))) {
    return scopeLabel(run);
  }
  if (run.kind !== "DB_FULL" || run.status !== "OK") return statusLabel(run.status);
  const started = Date.parse(run.startedAt ?? "");
  const finished = Date.parse(run.finishedAt ?? "");
  const last = Date.parse(backupState.value?.lastSuccess ?? "");
  return run.sizeBytes != null && run.sizeBytes >= 0 && started <= finished && finished <= last
    ? run.verification === "PG_VERIFYBACKUP" && run.backupId && run.runId && run.backupManifestSha256
      ? "校验成功报告" : "报告成功，制品待核"
    : "未确认";
}
</script>

<template>
  <section aria-label="备份与恢复记录">
    <p
      v-if="!online || query.isPaused.value"
      role="status"
    >
      网络已断开，尚未核对当前备份和恢复记录。
    </p>
    <p
      v-else-if="query.isFetching.value || query.isPending.value"
      role="status"
    >
      正在读取备份和恢复记录…
    </p>
    <div
      v-else-if="query.isError.value"
      role="alert"
      class="tool-error"
    >
      <p>备份记录读取失败，当前结果未确认。</p>
      <el-button
        text
        @click="query.refetch()"
      >
        重试读取
      </el-button>
    </div>
    <template v-else-if="evidence">
      <div class="backup-summaries">
        <section aria-label="当日数据库全备">
          <h3>当日数据库全备</h3>
          <template v-if="dailyProof">
            <p>计划日 {{ dailyProof.plannedDay }} 已收到校验通过的全备报告。</p>
            <p>完成于 {{ formatDateTime(dailyProof.finishedAt) }}</p>
            <details>
              <summary>制品 {{ dailyProof.backupId }}</summary>
              <p>执行编号 {{ dailyProof.runId }}</p>
              <p class="backup-digest">
                清单 SHA-256 {{ dailyProof.backupManifestSha256 }}
              </p>
            </details>
          </template>
          <p v-else>
            计划日待核。请核对调度记录、任务编号及对应制品的校验依据。
          </p>
        </section>
        <section aria-label="当日启动的全备报告">
          <h3>全备启动记录 {{ reportDay }}</h3>
          <p v-if="!reportDay">
            未取得服务器日期，请核对任务记录。
          </p>
          <p v-else-if="!dailyFull.length">
            最近 100 条中未见当日全备记录，请核对实际启动时间。
          </p>
          <template v-else>
            <p
              v-for="run in dailyFull"
              :key="run.id"
            >
              开始 {{ formatDateTime(run.startedAt) }} · 完成 {{ formatDateTime(run.finishedAt, "未记录") }} ·
              {{ reportStatus(run) }}
            </p>
            <p>按开始时间列出最近 100 条中的全备报告。跨日补跑请按原计划日核对。</p>
          </template>
        </section>
        <section aria-label="数据库备份状态">
          <h3>最近有效数据库全备</h3>
          <p>{{ formatDateTime(backupState?.lastSuccess, "未记录成功") }}</p>
          <p v-if="backupState?.thresholdMinutes != null">
            配置的最长全备间隔为 {{ backupState.thresholdMinutes }} 分钟
          </p>
          <el-alert
            v-if="backupState?.overdue"
            :title="backupState.lastSuccess ? '数据库全备超过配置时限' : '未读取到有效数据库全备'"
            type="warning"
            :closable="false"
          />
        </section>
        <section aria-label="日常文件范围">
          <h3>最近在线文件备份</h3>
          <template v-if="latestOnline">
            <p>{{ scopeLabel(latestOnline) }}</p>
            <p>开始 {{ formatDateTime(latestOnline.startedAt, "未记录") }} · 完成 {{ formatDateTime(latestOnline.finishedAt, "未记录") }}</p>
            <p>仅核对本次分类和年份，归档卷另查。</p>
          </template>
          <p v-else>
            最近 100 条中未见在线文件备份报告。
          </p>
        </section>
        <section aria-label="最近恢复演练记录">
          <h3>最近恢复演练记录</h3>
          <template v-if="latestRestore">
            <p>演练状态报告：<strong>{{ scopeLabel(latestRestore) }}</strong></p>
            <p>开始 {{ formatDateTime(latestRestore.startedAt, "未记录") }} · 完成 {{ formatDateTime(latestRestore.finishedAt, "未记录") }}</p>
            <p>仅为最近 100 条中的演练状态报告，不代表恢复验收。业务记录和附件需另行抽查。</p>
          </template>
          <p v-else>
            近 100 条记录中未见恢复演练，不代表已通过恢复验证。
          </p>
        </section>
      </div>
      <el-table
        :data="evidence.runs ?? []"
        empty-text="没有已登记的备份或恢复演练记录"
      >
        <el-table-column label="类型">
          <template #default="{ row }">
            {{ kindLabels[row.kind] ?? "未知类型" }}
          </template>
        </el-table-column>
        <el-table-column label="开始时间">
          <template #default="{ row }">
            {{ formatDateTime(row.startedAt, "未记录") }}
          </template>
        </el-table-column>
        <el-table-column label="完成时间">
          <template #default="{ row }">
            {{ formatDateTime(row.finishedAt, "未记录") }}
          </template>
        </el-table-column>
        <el-table-column label="状态报告">
          <template #default="{ row }">
            {{ reportStatus(row) }}
          </template>
        </el-table-column>
        <el-table-column
          prop="sizeBytes"
          label="字节"
          align="right"
        />
      </el-table>
    </template>
  </section>
</template>

<style scoped>
.backup-digest { overflow-wrap: anywhere; }
.backup-summaries {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 16rem), 1fr));
  gap: 12px;
  margin-block: 12px;
}

.backup-summaries section {
  padding: 12px;
  border: 1px solid var(--el-border-color);
  border-radius: var(--el-border-radius-base);
}

.backup-summaries h3 {
  margin-block-start: 0;
}
</style>
