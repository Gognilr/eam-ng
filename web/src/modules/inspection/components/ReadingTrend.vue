<script setup lang="ts">
import { computed, ref, shallowRef } from "vue";
import { useRoute } from "vue-router";
import PageList from "@/components/PageList/PageList.vue";
import { inspection, type InspectionSchema as Schema, type SeriesQuery } from "@/api/inspection";
import { formatDateTime } from "@/utils/date-time";
import {
  factoryDayRange,
  levelLabel,
  readingDays,
  readingUnit,
  unconfirmed,
} from "../execution-facts";
import { comparableRuns, previousMeasure, samePoint, sharesFrozenMeasure } from "../reading-series";
import { pageSize, useInspectionRead } from "../requests";

const props = defineProps<{
  reading: Schema["InspectionReading"];
  snapshot?: Schema["TaskSnapshot"];
}>();
const route = useRoute();
const days = readingDays(props.reading.recordAt);
const first = ref(days.first);
const last = ref(days.last);
const dateRange = shallowRef(factoryDayRange(first.value, last.value));
const validation = ref("");
const page = ref(1);
const series = useInspectionRead((): SeriesQuery | undefined => {
  const row = props.reading;
  if (!row.equipmentId || !row.itemCode || !dateRange.value) return;
  return {
    ...dateRange.value,
    equipmentId: row.equipmentId,
    itemCode: row.itemCode,
    pointCode: row.pointCode ?? undefined,
  };
}, inspection.series);
const points = computed(() =>
  (series.data.value ?? []).filter((point) => samePoint(point.pointCode, props.reading.pointCode)),
);
const pageRows = computed(() =>
  points.value
    .slice((page.value - 1) * pageSize, page.value * pageSize)
    .map((point) => ({ point, link: sourceLink(point) })),
);
const previous = computed(() => previousMeasure(points.value, props.reading));

function units(point: Schema["MeasureSeriesPoint"]) {
  return sharesFrozenMeasure(point, props.reading, props.snapshot)
    ? (readingUnit(props.snapshot, props.reading) ?? unconfirmed)
    : unconfirmed;
}

function sourceLink(point: Schema["MeasureSeriesPoint"]) {
  if (!point.recordId || point.recordId === props.reading.id) return;
  if (route.name === "inspection.record.detail") {
    return {
      name: "inspection.record.detail",
      params: { recordId: point.recordId },
      query: route.query,
    };
  }
  if (!point.taskId) return;
  const query = { ...route.query };
  if (point.taskId !== props.reading.taskId) delete query.recordsPage;
  return {
    name: "inspection.task.record",
    params: { id: point.taskId, recordId: point.recordId },
    query,
  };
}

const chart = computed(() => {
  const runs = comparableRuns(points.value, props.reading, props.snapshot);
  if (!runs.some((run) => run.length > 1)) return;
  const bounds = runs.flat().reduce(
    (range, point) => ({
      min: Math.min(range.min, point.value),
      max: Math.max(range.max, point.value),
      start: Math.min(range.start, point.time),
      end: Math.max(range.end, point.time),
    }),
    { min: Infinity, max: -Infinity, start: Infinity, end: -Infinity },
  );
  if (!Number.isFinite(bounds.max - bounds.min)) return;
  return {
    ...bounds,
    runs: runs.map((run) =>
      run.map((sample) => ({
        x: 60 + ((sample.time - bounds.start) / (bounds.end - bounds.start)) * 430,
        y:
          bounds.max === bounds.min
            ? 55
            : 96 - ((sample.value - bounds.min) / (bounds.max - bounds.min)) * 82,
      })),
    ),
  };
});

function apply() {
  const dates = factoryDayRange(first.value, last.value);
  if (!dates) {
    validation.value = "请填写有效的起止日期，起日不能晚于止日。";
    return;
  }
  validation.value = "";
  page.value = 1;
  dateRange.value = dates;
}
</script>

<template>
  <PageList
    title="同一测点读数趋势"
    heading-level="h2"
    :page="page"
    :page-size="pageSize"
    :total="points.length"
    @page-change="page = $event"
  >
    <template #filters>
      <form
        class="inspection-line"
        @submit.prevent="apply"
      >
        <label>采集日期从
          <input
            v-model="first"
            type="date"
            required
          ></label>
        <label>至
          <input
            v-model="last"
            type="date"
            required
            :min="first || undefined"
          ></label>
        <button type="submit">
          查询读数
        </button>
        <span
          v-if="validation"
          role="alert"
        >{{ validation }}</span>
      </form>
    </template>
    <div class="inspection-stack">
      <p
        v-if="series.busy.value"
        role="status"
      >
        正在读取授权测点…
      </p>
      <p
        v-else-if="series.failure.value"
        role="alert"
      >
        {{ series.failure.value }}
        <button
          type="button"
          @click="series.refresh"
        >
          重试趋势
        </button>
      </p>
      <p v-else-if="!series.data.value">
        请选择可查询的采集时段。
      </p>
      <template v-else>
        <dl class="inspection-facts">
          <div>
            <dt>前次可见读数（所选时段）</dt>
            <dd v-if="previous">
              {{ previous.value }} · 单位 {{ units(previous) }} ·
              {{ formatDateTime(previous.recordAt, unconfirmed) }}
              <span v-if="previous.timeSuspect"> · 时钟存疑</span>
            </dd>
            <dd v-else>
              所选时段未找到早于本次的可见读数。
            </dd>
          </div>
        </dl>
        <p v-if="!points.length">
          该时段没有可见的同一测点读数。
        </p>
        <template v-else>
          <figure
            v-if="chart"
            class="inspection-trend"
          >
            <svg
              viewBox="0 0 500 110"
              role="img"
              aria-label="同口径读数曲线"
              focusable="false"
            >
              <path
                d="M60 10 V96 H490"
                stroke="currentColor"
                fill="none"
              />
              <text
                x="54"
                :y="chart.min === chart.max ? 59 : 19"
                text-anchor="end"
                fill="currentColor"
              >
                {{ chart.max }}
              </text>
              <text
                v-if="chart.min !== chart.max"
                x="54"
                y="96"
                text-anchor="end"
                fill="currentColor"
              >
                {{ chart.min }}
              </text>
              <g
                v-for="(run, index) in chart.runs"
                :key="index"
              >
                <polyline
                  :points="run.map((point) => point.x + ',' + point.y).join(' ')"
                  fill="none"
                  stroke="currentColor"
                />
                <circle
                  v-for="point in run"
                  :key="point.x"
                  :cx="point.x"
                  :cy="point.y"
                  r="2.5"
                  fill="currentColor"
                />
              </g>
            </svg>
            <figcaption>
              {{ formatDateTime(new Date(chart.start).toISOString()) }} 至
              {{ formatDateTime(new Date(chart.end).toISOString()) }} ·
              {{ readingUnit(snapshot, reading) }}
            </figcaption>
          </figure>
          <p class="inspection-muted">
            单位或版本未核实、时钟存疑及断点处保留逐笔读数。
          </p>
          <div class="inspection-table">
            <table>
              <thead>
                <tr>
                  <th scope="col">
                    现场时间
                  </th>
                  <th scope="col">
                    读数
                  </th>
                  <th scope="col">
                    单位
                  </th>
                  <th scope="col">
                    原判与标记
                  </th>
                  <th scope="col">
                    来源
                  </th>
                </tr>
              </thead>
              <tbody>
                <tr
                  v-for="{ point, link } in pageRows"
                  :key="point.recordId"
                >
                  <td :title="point.recordAt">
                    {{ formatDateTime(point.recordAt, unconfirmed) }}
                  </td>
                  <td>{{ point.value ?? unconfirmed }}</td>
                  <td>{{ units(point) }}</td>
                  <td>
                    {{ levelLabel(point.level) }}
                    <span v-if="point.timeSuspect"> · 时钟存疑</span>
                    <span v-if="point.sameValueFlag"> · 连续同值</span>
                  </td>
                  <td>
                    <span v-if="point.recordId && point.recordId === reading.id">本次记录</span>
                    <RouterLink
                      v-else-if="link"
                      :to="link"
                    >
                      查看原记录
                    </RouterLink>
                    <span v-else>{{ unconfirmed }}</span>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </template>
      </template>
    </div>
  </PageList>
</template>
