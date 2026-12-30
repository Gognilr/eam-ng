<script setup lang="ts">
import { computed } from "vue";
import { formatDateTime } from "@/utils/date-time";
import type { InspectionSchema as S } from "@/api/inspection";

const props = defineProps<{ unit: S["CareUnit"]; row: S["CareObservation"] }>();
const dots = computed(() => {
  const record = props.row.original;
  const unitCode = record?.item?.unitCode;
  if (!record?.id || record.version === undefined || !unitCode) return [];
  const samples = (props.unit.history ?? []).flatMap(batch => {
    const time = Date.parse(batch.occurredAt ?? "");
    const value = batch.readings?.find(entry => entry.original?.id === record.id &&
      entry.original?.version === record.version && entry.original?.item?.unitCode === unitCode &&
      entry.reading?.pointCode === props.row.reading?.pointCode)?.reading?.value;
    if (!value?.trim() || !Number.isFinite(time) || !Number.isFinite(Number(value))) return [];
    return [{ time, value, label: formatDateTime(batch.occurredAt) + " · " + value + " " + unitCode }];
  }).sort((a,b) => a.time - b.time);
  const first = samples.at(0);
  const last = samples.at(-1);
  if (!first || !last) return [];
  const low = samples.reduce((v,x) => Math.min(v,Number(x.value)),Number(first.value));
  const high = samples.reduce((v,x) => Math.max(v,Number(x.value)),Number(first.value));
  return samples.map(x => ({
    ...x,
    cx: last.time === first.time ? 220 : 12 + 416 * (x.time - first.time) / (last.time - first.time),
    cy: high === low ? 60 : 108 - 96 * (Number(x.value) - low) / (high - low),
  }));
});
</script>

<template>
  <p v-if="!dots.length">
    没有同版本、同单位的可比读数
  </p>
  <figure v-else>
    <svg
      viewBox="0 0 440 120"
      role="img"
      aria-label="按实际采集时间排列的测量原值"
    >
      <path
        d="M 6 4 V 114 H 436"
        stroke="currentColor"
        fill="none"
      />
      <circle
        v-for="point in dots"
        :key="point.time"
        :cx="point.cx"
        :cy="point.cy"
        r="3"
        fill="currentColor"
      >
        <title>{{ point.label }}</title>
      </circle>
    </svg>
    <figcaption>按采集时间排列，同一测点只显示同版本原值。缺测处不连线。</figcaption>
    <ol>
      <li
        v-for="point in dots"
        :key="point.time"
      >
        {{ point.label }}
      </li>
    </ol>
  </figure>
</template>

<style scoped>
figure { margin: 8px 0; max-width: 640px; }
svg { width: 100%; }
</style>
