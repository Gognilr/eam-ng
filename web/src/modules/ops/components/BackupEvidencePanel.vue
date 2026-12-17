<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from "vue";
import { onlineManager, useQuery } from "@tanstack/vue-query";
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
// 服从服务器 startedAt DESC、id DESC 和最近 100 条记录的边界，不挑最近成功覆盖最新失败。
const latestRestore = computed(() => evidence.value?.runs?.find((run) => run.kind === "RESTORE_TEST"));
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
        <section aria-label="数据库备份状态">
          <h3>数据库最近成功备份</h3>
          <p>{{ formatDateTime(backupState?.lastSuccess, "未记录成功") }}</p>
          <p v-if="backupState?.thresholdMinutes != null">
            配置的最长备份间隔：{{ backupState.thresholdMinutes }} 分钟
          </p>
          <el-alert
            v-if="backupState?.overdue"
            :title="backupState.lastSuccess ? '数据库成功备份超过配置时限' : '未读取到数据库成功备份'"
            type="warning"
            :closable="false"
          />
        </section>
        <section aria-label="最近恢复演练记录">
          <h3>最近恢复演练记录</h3>
          <template v-if="latestRestore">
            <p>演练状态报告：<strong>{{ statusLabel(latestRestore.status) }}</strong></p>
            <p>开始 {{ formatDateTime(latestRestore.startedAt, "未记录") }} · 完成 {{ formatDateTime(latestRestore.finishedAt, "未记录") }}</p>
            <p>仅为最近 100 条中的演练状态报告，不代表恢复验收。</p>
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
        <el-table-column label="完成时间">
          <template #default="{ row }">
            {{ formatDateTime(row.finishedAt, "未记录") }}
          </template>
        </el-table-column>
        <el-table-column label="状态报告">
          <template #default="{ row }">
            {{ statusLabel(row.status) }}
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
