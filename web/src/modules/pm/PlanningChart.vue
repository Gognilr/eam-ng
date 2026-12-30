<script setup lang="ts">
import { computed, ref } from "vue";
import type { components } from "@/api/generated/schema";
type Row = components["schemas"]["PmView"];
const props = defineProps<{ items: Row[]; start: string; end: string; editable: boolean }>();
const emit = defineEmits<{ move: [row: Row, start: string, end: string]; open: [row: Row] }>();
const display = ref("甘特图");
const grouping = ref("装置");
const current = ref<Row>();
const day = 86400000;
const date = (s: string, offset: number) => new Date(Date.parse(s) + offset * day).toISOString().slice(0, 10);
const count = (from: string, to: string) => Math.round((Date.parse(to) - Date.parse(from)) / day);
const days = computed(() => Array.from({ length: count(props.start, props.end) + 1 }, (_, n) => date(props.start, n)));
function group(row: Row) {
  const line = row.detail as { specialty?:string; item?: { executor?: string; work?: { stop?: string } } };
  return (grouping.value === "专业" ? line?.specialty : grouping.value === "停机窗口" ? line?.item?.work?.stop : grouping.value === "执行单位" ? line?.item?.executor : row.unit) ?? "未分组";
}
const entries = computed(() => [...props.items].sort((a, b) => group(a).localeCompare(group(b)) || String(a.start).localeCompare(String(b.start))));
function drop(start: string) {
  const row = current.value;
  current.value = undefined;
  if (!props.editable || !row?.start || !row.end || row.start === start) return;
  const end = date(start, count(row.start, row.end));
  if (end <= props.end) emit("move", row, start, end);
}
</script>
<template>
  <div class="bar">
    <button
      v-for="v in ['甘特图','日历','列表']"
      :key="v"
      :aria-pressed="display===v"
      @click="display=v"
    >
      {{ v }}
    </button>
    <label>分组 <select v-model="grouping"><option>装置</option><option>专业</option><option>执行单位</option><option>停机窗口</option></select></label>
    <span v-if="editable">拖动横条或打开计划项调整日期</span>
  </div>
  <div
    v-if="display==='甘特图'"
    class="chart"
    :style="{ gridTemplateColumns: '190px repeat('+days.length+', 34px)' }"
  >
    <strong>计划项</strong><span
      v-for="d in days"
      :key="d"
      :title="d"
    >{{ d.endsWith('-01') ? d.slice(5,7)+'月' : d.slice(-2) }}</span>
    <template
      v-for="(row,n) in entries"
      :key="row.id"
    >
      <button
        class="label"
        :style="{ gridRow:n+2 }"
        :title="group(row)"
        @click="emit('open',row)"
      >
        {{ group(row) }} · {{ row.title }}
      </button>
      <span
        v-for="(d,i) in days"
        :key="d"
        :style="{gridColumn:i+2,gridRow:n+2}"
        @dragover.prevent
        @drop.prevent="drop(d)"
      />
      <button
        v-if="row.start && row.end"
        class="block"
        :draggable="editable && row.availableActions?.includes('edit')"
        :style="{gridRow:n+2,gridColumn:(count(start,row.start)+2)+' / span '+(count(row.start,row.end)+1)}"
        :title="row.start+' 至 '+row.end"
        @dragstart="current=row"
        @dragend="current=undefined"
        @click="emit('open',row)"
      >
        {{ row.title }}
      </button>
    </template>
  </div>
  <div
    v-else-if="display==='日历'"
    class="calendar"
  >
    <div
      v-for="d in days"
      :key="d"
    >
      <strong>{{ d.slice(5) }}</strong>
      <button
        v-for="item in entries.filter(r => r.start && r.end && r.start<=d && r.end>=d)"
        :key="item.id"
        @click="emit('open',item)"
      >
        {{ item.title }}
      </button>
    </div>
  </div>
  <table v-else>
    <tbody>
      <tr
        v-for="row in entries"
        :key="row.id"
      >
        <td>{{ group(row) }}</td><td>
          <button @click="emit('open',row)">
            {{ row.title }}
          </button>
        </td>
        <td>{{ row.start }} 至 {{ row.end }}</td><td>
          <RouterLink
            v-if="row.order"
            :to="'/maint/work-orders/'+row.order"
          >
            查工单
          </RouterLink>
        </td>
      </tr>
    </tbody>
  </table>
</template>
<style scoped>
.chart { display:grid; overflow:auto; font-variant-numeric:tabular-nums; margin-block:12px }
.chart span,.chart strong { text-align:center; padding:6px 0; min-height:34px; border:1px solid #dbe2e8 }
.label { position:sticky; left:0; z-index:2; background:white; text-align:left; overflow:hidden }
.block { background:#d8e9f5; color:#123e59; overflow:hidden; white-space:nowrap; margin:3px 0; z-index:1 }
.calendar { display:grid; grid-template-columns:repeat(7,minmax(90px,1fr)); overflow:auto }
.calendar div { border:1px solid #dbe2e8; min-height:76px; padding:5px }
.calendar button { display:block; width:100% }
</style>
