<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from "vue";
import { onlineManager, useQuery, useQueryClient } from "@tanstack/vue-query";
import { opsJobs, runOpsJob } from "@/api/ops";
import { ApiError, errorMessage, httpStatus } from "@/api/problem";
import { formatDateTime } from "@/utils/date-time";

const props = defineProps<{ canRun: boolean }>();
const cache = useQueryClient();
const key = ["ops", "jobs"] as const;
const online = ref(onlineManager.isOnline() && navigator.onLine);
const stop = onlineManager.subscribe((value) => { online.value = value; });
let active = true;
onBeforeUnmount(() => { active = false; stop(); });

const query = useQuery({
  queryKey: key,
  queryFn: ({ signal }) => opsJobs(signal),
  refetchOnMount: "always",
});
const rows = computed(() => online.value && query.isSuccess.value && !query.isFetching.value
  && !query.isPaused.value ? query.data.value : undefined);
const busyCode = ref<string>();
const receipt = ref<{ code: string; id: string }>();
const runFailure = ref("");
const labels: Readonly<Record<string, string>> = { OK: "执行成功", FAILED: "执行失败", SKIPPED: "已跳过", RUNNING: "执行中" };
function statusLabel(status?: string): string { return status ? labels[status] ?? status : "状态未提供"; }

async function run(code?: string): Promise<void> {
  if (!props.canRun || !code || busyCode.value ||
    !rows.value?.some((item) => item.code === code && item.availableActions?.includes("run"))) return;
  busyCode.value = code;
  receipt.value = undefined;
  runFailure.value = "";
  try {
    const result = await runOpsJob(code);
    if (!result.id?.trim()) throw new Error("未收到完整的受理编号。");
    if (active) receipt.value = { code, id: result.id };
  } catch (error) {
    if (active) runFailure.value = error instanceof ApiError && error.status < httpStatus.internalServerError
      ? errorMessage(error)
      : "无法确认是否已受理，请先核对当前任务与执行记录，不要直接重复触发。";
  } finally {
    // 调度写入由后端决定；只重新读取，绝不因查询失败重试 POST。
    if (active) {
      await cache.invalidateQueries({ queryKey: key });
      busyCode.value = undefined;
    }
  }
}
</script>

<template>
  <section aria-label="调度任务与历史执行">
    <p
      v-if="receipt"
      role="status"
      class="run-receipt"
    >
      服务器已受理 <strong>{{ receipt.code }}</strong> 的手动触发，编号
      <span class="font-mono">{{ receipt.id }}</span>。受理不代表已执行，执行记录按任务显示，不与该受理编号逐条对应。
    </p>
    <p
      v-if="runFailure"
      role="alert"
      class="tool-error"
    >
      {{ runFailure }}
    </p>
    <p
      v-if="!online || query.isPaused.value"
      role="status"
    >
      网络已断开，尚未核对当前任务和操作。
    </p>
    <p
      v-else-if="query.isFetching.value"
      role="status"
    >
      正在读取定时任务…
    </p>
    <div
      v-else-if="query.isError.value"
      role="alert"
      class="tool-error"
    >
      <p>任务读取失败：{{ errorMessage(query.error.value) }}</p>
      <el-button
        text
        @click="query.refetch()"
      >
        重试读取
      </el-button>
    </div>
    <el-table
      v-else-if="rows"
      :data="rows"
      empty-text="暂无定时任务"
    >
      <el-table-column
        prop="code"
        label="任务"
        min-width="210"
      />
      <el-table-column
        prop="ownerModule"
        label="模块"
        min-width="95"
      />
      <el-table-column
        label="最近执行"
        min-width="210"
      >
        <template #default="{ row }">
          <details v-if="row.recentExecutions?.length">
            <summary>{{ statusLabel(row.recentExecutions[0].status) }} · {{ formatDateTime(row.recentExecutions[0].startedAt, '—') }}</summary>
            <p>历史执行</p>
            <ol>
              <li
                v-for="attempt in row.recentExecutions"
                :key="attempt.id"
              >
                <strong>{{ statusLabel(attempt.status) }}</strong> ·
                {{ attempt.manual === true ? "手动触发" : attempt.manual === false ? "定时触发" : "触发方式未登记" }}
                <br>
                开始 {{ formatDateTime(attempt.startedAt, '—') }} · 结束 {{ formatDateTime(attempt.finishedAt, '—') }}
              </li>
            </ol>
          </details>
          <span v-else>暂无执行记录</span>
        </template>
      </el-table-column>
      <el-table-column
        label="操作"
        min-width="130"
      >
        <template #default="{ row }">
          <el-button
            v-if="canRun && row.availableActions?.includes('run')"
            :loading="busyCode === row.code"
            :disabled="!!busyCode"
            @click="run(row.code)"
          >
            手动执行
          </el-button>
        </template>
      </el-table-column>
    </el-table>
  </section>
</template>

<style scoped>
.run-receipt { overflow-wrap: anywhere; }
summary { cursor: pointer; }
ol { margin: 6px 0; padding-inline-start: 1.25rem; }
li { padding-block: 4px; }
</style>
