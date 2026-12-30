<script setup lang="ts">
import { computed } from "vue";
import type { components } from "@/api/generated/schema";
import { formatDateTime } from "@/utils/date-time";

const pointsForLine = 2;
const props = defineProps<{ evidence: components["schemas"]["ForecastEvidence"] }>();
const chart = computed(() => {
  const { trace, estimate, evaluated } = props.evidence;
  const samples = trace?.samples ?? [];
  if (samples.length < pointsForLine || samples.some(p => !Number.isFinite(p.value) || !Number.isFinite(Date.parse(p.at ?? "")))) return;
  const first = samples[0]!.at!;
  const last = samples[samples.length - 1]!.at!;
  const start = Date.parse(first);
  const end = Date.parse(estimate?.crossing ?? last);
  if (!(end > start)) return;
  const values = samples.map(p => p.value!);
  if (estimate?.limit != null && estimate.fitted != null) values.push(estimate.limit, estimate.fitted);
  const bottom = Math.min(...values);
  const top = Math.max(...values);
  const x = (day: string) => 70 + 560 * (Date.parse(day) - start) / (end - start);
  const y = (value: number) => top === bottom ? 100 : 176 - 146 * (value - bottom) / (top - bottom);
  const points = samples.map(p => ({ x: x(p.at!), y: y(p.value!), label: formatDateTime(p.at) + " · " + p.value }));
  const future = estimate?.crossing && evaluated && estimate.limit != null && estimate.fitted != null
    ? { x: x(evaluated), y: y(estimate.fitted), line: y(estimate.limit), limit: estimate.limit } : undefined;
  return { points, line: points.map(p => [p.x, p.y].join(",")).join(" "), future, top, bottom,
    first: formatDateTime(first), end: formatDateTime(estimate?.crossing ?? last) };
});
</script>

<template>
  <figure v-if="chart">
    <svg
      viewBox="0 0 660 220"
      role="img"
      aria-label="按现场时间排列的测量值和预计触限时间"
    >
      <path
        d="M70,16 V186 H638"
        fill="none"
        stroke="#84909b"
      />
      <text
        x="60"
        y="32"
        text-anchor="end"
      >{{ Number(chart.top.toPrecision(5)) }}</text>
      <text
        x="60"
        y="178"
        text-anchor="end"
      >{{ Number(chart.bottom.toPrecision(5)) }}</text>
      <text
        x="70"
        y="207"
      >{{ chart.first }}</text>
      <text
        x="630"
        y="207"
        text-anchor="end"
      >{{ chart.end }}</text>
      <polyline
        :points="chart.line"
        stroke="currentColor"
        stroke-width="2"
        fill="none"
      />
      <circle
        v-for="point in chart.points"
        :key="point.x"
        :cx="point.x"
        :cy="point.y"
        r="3"
        fill="currentColor"
      >
        <title>{{ point.label }}</title>
      </circle>
      <g v-if="chart.future">
        <line
          x1="70"
          x2="630"
          :y1="chart.future.line"
          :y2="chart.future.line"
          stroke="#ad4319"
        />
        <line
          class="projection"
          :x1="chart.future.x"
          :y1="chart.future.y"
          x2="630"
          :y2="chart.future.line"
          stroke="#ad4319"
          stroke-dasharray="7 5"
          stroke-width="2"
        />
      </g>
    </svg>
    <figcaption>实线为实测值（{{ evidence.trace?.key?.unit }}）<span v-if="chart.future">，虚线为拟合外推，报警值 {{ chart.future.limit }}</span></figcaption>
  </figure>
</template>

<style scoped>
figure { max-width: 760px; margin: 12px 0; }
svg { width: 100%; display: block; font-size: 13px; }
figcaption { font-size: 13px; }
</style>
