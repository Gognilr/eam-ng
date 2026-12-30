<script setup lang="ts">
import { computed } from "vue";
import { useRoute, useRouter } from "vue-router";
import { inspection, type InspectionSchema as Schema } from "@/api/inspection";
import { ApiError, httpStatus } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";
import { formatDateTime } from "@/utils/date-time";
import PhotoEvidence from "../components/PhotoEvidence.vue";
import ReadingTrend from "../components/ReadingTrend.vue";
import {
  factoryDayRange,
  frozenItem,
  levelLabel,
  machineName,
  pointName,
  readingDays,
  readingName,
  readingUnit,
  readingValue,
  requireMatchingHistory,
  timingLabel,
  unconfirmed,
} from "../execution-facts";
import { states } from "../labels";
import { samePoint } from "../reading-series";
import { pageSize, useInspectionRead } from "../requests";

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();
const taskId = computed(() => (typeof route.params.id === "string" ? route.params.id : ""));
const recordId = computed(() =>
  typeof route.params.recordId === "string" ? route.params.recordId : "",
);
const back = computed(() =>
  taskId.value
    ? { name: "inspection.task.detail", params: { id: taskId.value }, query: route.query }
    : { name: "inspection.record.list", query: route.query },
);
type Original = {
  snapshot?: Schema["TaskSnapshot"];
  reading: Schema["InspectionReading"];
  action?: Schema["InspectionAction"];
  machine?: Schema["MachineConfirmation"];
};
const original = useInspectionRead(
  () =>
    recordId.value
      ? { taskId: taskId.value, id: recordId.value, canReadTask: auth.can("inspection:task:view") }
      : undefined,
  async (selection, signal): Promise<Original> => {
    const reading = await inspection.record(selection.id, signal);
    if (reading.id !== selection.id || (selection.taskId && reading.taskId !== selection.taskId)) {
      throw new ApiError(httpStatus.notFound, { detail: "当前任务内没有可查看的该条记录。" });
    }
    signal.throwIfAborted();
    if (!selection.canReadTask || !reading.taskId) return { reading };
    const [task, history] = await Promise.all([
      inspection.task(reading.taskId, signal),
      inspection.execution(reading.taskId, signal),
    ]);
    if (task.task?.id !== reading.taskId) {
      throw new ApiError(httpStatus.notFound, { detail: "记录的任务原件不可查看。" });
    }
    requireMatchingHistory(reading.taskId, task.task.version, history);
    const action = history.actions?.find((entry) => reading.opId && entry.opId === reading.opId);
    const machine = history.machines?.find(
      (entry) =>
        reading.opId && entry.opId === reading.opId && entry.equipmentId === reading.equipmentId,
    );
    return { snapshot: task.snapshot, reading, action, machine };
  },
);
const entry = computed(() => original.data.value);
const countHistory = useInspectionRead(() => {
  const row = entry.value?.reading;
  if (row?.itemType !== "COUNT" || !row.recordAt || !row.equipmentId || !row.checkItemId) return;
  const days = readingDays(row.recordAt);
  const dates = factoryDayRange(days.first, days.last);
  if (!dates) return;
  return {
    equipmentId: row.equipmentId,
    checkItemId: row.checkItemId,
    itemCode: row.itemCode,
    pointCode: row.pointCode ?? undefined,
    from: dates.from,
    to: row.recordAt,
    size: pageSize,
    page: 1,
  };
}, inspection.records);
const previousCount = computed(() =>
  countHistory.data.value?.items?.find(
    (row) =>
      row.itemType === "COUNT" &&
      samePoint(row.pointCode, entry.value?.reading.pointCode) &&
      row.checkItemId === entry.value?.reading.checkItemId &&
      row.equipmentId === entry.value?.reading.equipmentId &&
      row.valueInt != null,
  ),
);

function stateLabel(state?: string) {
  return state && Object.hasOwn(states, state) ? states[state as keyof typeof states] : unconfirmed;
}
</script>

<template>
  <div class="inspection-stack">
    <RouterLink
      :to="back"
      class="inspection-back"
    >
      {{ taskId ? "返回任务与记录列表" : "返回巡检记录列表" }}
    </RouterLink>
    <section class="inspection-panel">
      <h1>{{ entry ? readingName(entry.snapshot, entry.reading) : "巡检现场记录" }}</h1>
      <RouterLink
        v-if="entry?.reading.equipmentId && auth.can('inspection:anomaly:view') && router.hasRoute('inspection.anomaly.list')"
        :to="{ name: 'inspection.anomaly.list', query: { equipmentId: entry.reading.equipmentId,
                                                         checkItemId: entry.reading.checkItemId, pointCode: entry.reading.pointCode } }"
      >
        查看该项历次异常与复查
      </RouterLink>
      <p
        v-if="original.busy.value"
        role="status"
      >
        正在核对现场记录与任务原件…
      </p>
      <p
        v-else-if="original.failure.value"
        role="alert"
      >
        {{ original.failure.value }}
      </p>
      <div class="inspection-line">
        <button
          type="button"
          :disabled="original.busy.value"
          @click="original.refresh"
        >
          重新读取原件
        </button>
      </div>
      <template v-if="entry">
        <div class="inspection-line">
          <strong>原判 · {{ levelLabel(entry.reading.level) }}</strong>
          <span>{{ machineName(entry.snapshot, entry.reading.equipmentId) }}</span>
          <span v-if="entry.reading.taskPointId">{{
            pointName(entry.snapshot, entry.reading.seq)
          }}</span>
        </div>
        <dl class="inspection-facts">
          <div>
            <dt>记录值</dt>
            <dd>
              {{ readingValue(entry.reading) }}
              <template v-if="entry.reading.itemType === 'MEASURE'">
                · 单位 {{ readingUnit(entry.snapshot, entry.reading) ?? unconfirmed }}
              </template>
            </dd>
          </div>
          <div>
            <dt>检查项版本</dt>
            <dd>{{ frozenItem(entry.snapshot, entry.reading)?.version ?? unconfirmed }}</dd>
          </div>
          <div>
            <dt>现场确认状态</dt>
            <dd>{{ stateLabel(entry.reading.equipState) }}</dd>
          </div>
          <div v-if="entry.machine">
            <dt>确认前设备状态</dt>
            <dd>{{ stateLabel(entry.machine.beforeState) }}</dd>
          </div>
          <div>
            <dt>现场采集</dt>
            <dd :title="entry.reading.recordAt">
              {{ formatDateTime(entry.reading.recordAt, unconfirmed) }}
            </dd>
          </div>
          <div>
            <dt>服务器接收</dt>
            <dd :title="entry.reading.receivedAt">
              {{ formatDateTime(entry.reading.receivedAt, unconfirmed) }}
            </dd>
          </div>
          <div>
            <dt>服务端时间判定</dt>
            <dd>{{ timingLabel(entry.action?.timing) }}</dd>
          </div>
          <div v-if="entry.reading.itemType === 'COUNT'">
            <dt>前次可见计数（截至本次采集，近 30 日）</dt>
            <dd
              v-if="countHistory.busy.value"
              role="status"
            >
              正在读取…
            </dd>
            <dd
              v-else-if="countHistory.failure.value"
              role="alert"
            >
              {{ countHistory.failure.value }}
              <button
                type="button"
                @click="countHistory.refresh"
              >
                重试计数查询
              </button>
            </dd>
            <dd v-else-if="previousCount">
              {{ previousCount.valueInt }} ·
              {{ formatDateTime(previousCount.recordAt, unconfirmed) }}
              <span v-if="previousCount.timeSuspect"> · 时钟存疑</span>
            </dd>
            <dd v-else>
              {{ unconfirmed }}
            </dd>
          </div>
        </dl>
        <ul
          v-if="
            entry.reading.timeSuspect ||
              entry.action?.timeSuspect ||
              entry.reading.sameValueFlag ||
              entry.action?.reason
          "
          class="inspection-options"
        >
          <li v-if="entry.reading.timeSuspect || entry.action?.timeSuspect">
            现场时钟存疑
          </li>
          <li v-if="entry.reading.sameValueFlag">
            服务端标记连续同值
          </li>
          <li v-if="entry.action?.reason">
            {{ entry.action.reason }}
          </li>
        </ul>
        <PhotoEvidence
          v-if="entry.reading.photoIds?.length"
          :file-ids="entry.reading.photoIds"
        />
      </template>
    </section>
    <ReadingTrend
      v-if="
        entry?.reading.itemType === 'MEASURE' && entry.reading.equipmentId && entry.reading.itemCode
      "
      :key="recordId"
      :reading="entry.reading"
      :snapshot="entry.snapshot"
    />
  </div>
</template>
