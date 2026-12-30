<script setup lang="ts">
import { computed } from "vue";
import { useRoute, useRouter } from "vue-router";
import PageList from "@/components/PageList/PageList.vue";
import { inspection, type InspectionSchema as Schema } from "@/api/inspection";
import { ApiError, httpStatus } from "@/api/problem";
import { formatDateTime } from "@/utils/date-time";
import {
  actionLabel,
  assessmentLabel,
  levelLabel,
  machineName,
  pointName,
  readingName,
  readingUnit,
  readingValue,
  requireMatchingHistory,
  timingLabel,
  unconfirmed,
} from "../execution-facts";
import { queryPage } from "../navigation";
import { pageSize, useInspectionRead } from "../requests";
import PhotoEvidence from "./PhotoEvidence.vue";

const props = defineProps<{
  taskId: string;
  taskVersion?: number;
  snapshot?: Schema["TaskSnapshot"];
}>();
const emit = defineEmits<{ "refresh-task": [] }>();
const route = useRoute();
const router = useRouter();
const page = computed(() => queryPage(route.query, "recordsPage"));
const history = useInspectionRead(
  () => ({ id: props.taskId, version: props.taskVersion }),
  async ({ id, version }, signal) =>
    requireMatchingHistory(id, version, await inspection.execution(id, signal)),
);
const records = useInspectionRead(
  () =>
    history.data.value ? { taskId: props.taskId, page: page.value, size: pageSize } : undefined,
  async (query, signal) => {
    const result = await inspection.records(query, signal);
    if (result.items?.some((row) => row.taskId !== query.taskId)) {
      throw new ApiError(httpStatus.conflict, { detail: "记录与当前任务不一致，请重新读取原件。" });
    }
    return result;
  },
);
const hadMissed = computed(() =>
  history.data.value?.assessments?.some((row) => row.kind === "MISSED"),
);

function labelAssessment(row: Schema["InspectionAssessment"]) {
  if (row.kind === "MISSED") return assessmentLabel(row.kind);
  const label = row.timing === "SUSPECT" ? "收件 · 时钟存疑" : assessmentLabel(row.kind);
  return hadMissed.value ? "补交 · " + label : label;
}
</script>

<template>
  <section class="inspection-panel">
    <h2>现场进度与判定</h2>
    <p
      v-if="history.busy.value"
      role="status"
    >
      正在读取现场进度…
    </p>
    <p
      v-else-if="history.failure.value"
      role="alert"
    >
      {{ history.failure.value }}
    </p>
    <div class="inspection-line">
      <button
        type="button"
        :disabled="history.busy.value"
        @click="emit('refresh-task')"
      >
        重新读取任务与现场记录
      </button>
    </div>
    <template v-if="history.data.value">
      <p>
        标签异常 {{ history.data.value.nfcAbnormalCount ?? unconfirmed }} 次
        <span v-if="history.data.value.timeSuspect"> · 服务端标记时钟存疑</span>
      </p>
      <section
        class="inspection-stack"
        aria-label="历次判定"
      >
        <p v-if="!history.data.value.assessments?.length">
          当前未返回漏检或交单判定。
        </p>
        <div
          v-for="result in history.data.value.assessments"
          :key="result.id"
          class="inspection-stack"
        >
          <div class="inspection-line">
            <strong>{{ labelAssessment(result) }}</strong>
            <span>判定于 {{ formatDateTime(result.assessedAt, unconfirmed) }}</span>
            <span v-if="result.completedAt">
              现场交单 {{ formatDateTime(result.completedAt, unconfirmed) }}
            </span>
            <span v-if="result.timing && result.timing !== 'SUSPECT'">{{
              timingLabel(result.timing)
            }}</span>
            <span v-if="result.timeSuspect && result.timing !== 'SUSPECT'">时钟存疑</span>
          </div>
          <ul class="inspection-options">
            <li>
              检查进度 {{ result.itemDone ?? unconfirmed }} / {{ result.itemTotal ?? unconfirmed }}
            </li>
            <li v-if="result.missedPoints?.length">
              <ul class="inspection-options">
                <li
                  v-for="seq in result.missedPoints"
                  :key="seq"
                >
                  漏点 · {{ pointName(snapshot, seq) }}
                </li>
              </ul>
            </li>
            <li v-else>
              漏点 · {{ result.missedPoints ? "无" : unconfirmed }}
            </li>
            <li v-if="result.missedItems?.length">
              <ul class="inspection-options">
                <li
                  v-for="item in result.missedItems"
                  :key="
                    JSON.stringify([item.seq, item.equipmentId, item.checkItemId, item.pointCode])
                  "
                >
                  缺项 · {{ pointName(snapshot, item.seq) }} ·
                  {{ machineName(snapshot, item.equipmentId) }} · {{ readingName(snapshot, item) }}
                </li>
              </ul>
            </li>
            <li v-else>
              缺项 · {{ result.missedItems ? "无" : unconfirmed }}
            </li>
            <li>标签异常 {{ result.nfcAbnormalCount ?? unconfirmed }} 次</li>
          </ul>
        </div>
      </section>
      <details v-if="history.data.value.actions?.length">
        <summary>打卡与收件记录</summary>
        <div class="inspection-table">
          <table>
            <thead>
              <tr>
                <th scope="col">
                  操作
                </th>
                <th scope="col">
                  现场时间
                </th>
                <th scope="col">
                  服务器接收
                </th>
                <th scope="col">
                  时间判定与凭据
                </th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="action in history.data.value.actions"
                :key="action.opId"
              >
                <td>
                  {{ actionLabel(action.action) }}
                  <span v-if="action.taskPointId"> · {{ pointName(snapshot, action.seq) }}</span>
                </td>
                <td :title="action.deviceTime">
                  {{ formatDateTime(action.deviceTime, unconfirmed) }}
                </td>
                <td :title="action.receivedAt">
                  {{ formatDateTime(action.receivedAt, unconfirmed) }}
                </td>
                <td>
                  {{ timingLabel(action.timing) }}
                  <span v-if="action.timeSuspect && action.timing !== 'SUSPECT'"> · 时钟存疑</span>
                  <p v-if="action.reason">
                    {{ action.reason }}
                  </p>
                  <PhotoEvidence
                    v-if="action.photoIds?.length"
                    :file-ids="action.photoIds"
                  />
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </details>
      <p v-else>
        当前未返回打卡或收件记录。
      </p>
    </template>
  </section>

  <PageList
    v-if="history.data.value"
    title="现场记录"
    heading-level="h2"
    :page="page"
    :page-size="pageSize"
    :total="records.data.value?.total ?? 0"
    @page-change="router.replace({ query: { ...route.query, recordsPage: $event } })"
  >
    <p
      v-if="records.busy.value"
      role="status"
    >
      正在读取现场记录…
    </p>
    <p
      v-else-if="records.failure.value"
      role="alert"
    >
      {{ records.failure.value }}
      <button
        type="button"
        @click="emit('refresh-task')"
      >
        重新读取原件
      </button>
    </p>
    <p v-else-if="!records.data.value?.items?.length">
      当前任务暂无可见的现场记录。终端可能仍待同步。
    </p>
    <div
      v-else
      class="inspection-table"
    >
      <table>
        <thead>
          <tr>
            <th scope="col">
              检查项与测点
            </th>
            <th scope="col">
              设备
            </th>
            <th scope="col">
              现场时间
            </th>
            <th scope="col">
              记录值
            </th>
            <th scope="col">
              原判
            </th>
          </tr>
        </thead>
        <tbody>
          <tr
            v-for="row in records.data.value.items"
            :key="row.id"
          >
            <td>
              <RouterLink
                v-if="row.id"
                :to="{
                  name: 'inspection.task.record',
                  params: { id: taskId, recordId: row.id },
                  query: route.query,
                }"
              >
                {{ readingName(snapshot, row) }}
              </RouterLink>
              <span v-else>{{ readingName(snapshot, row) }}</span>
            </td>
            <td>{{ machineName(snapshot, row.equipmentId) }}</td>
            <td :title="row.recordAt">
              {{ formatDateTime(row.recordAt, unconfirmed) }}
            </td>
            <td>{{ readingValue(row) }} {{ readingUnit(snapshot, row) }}</td>
            <td>{{ levelLabel(row.level) }}<span v-if="row.timeSuspect"> · 时钟存疑</span></td>
          </tr>
        </tbody>
      </table>
    </div>
  </PageList>
</template>
