<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { client, unwrap } from "@/api/client";
import type { components } from "@/api/generated/schema";
import { errorMessage } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";
import { formatDateTime } from "@/utils/date-time";
import ForecastTrend from "./ForecastTrend.vue";
import WorkFields from "./WorkFields.vue";

type M = components["schemas"];
type Warning = M["ForecastWarning"];
const props = defineProps<{ equipment?: string; selected?: string; installation?: string }>();
const auth = useAuthStore();
const allowed = computed(() => auth.can("pm:forecast:view") && auth.can("inspection:record:view") && auth.can("asset:equipment:view"));
const labels: Record<string, string> = { order: "生成预防性维护工单", backlog: "加入停机检修待办池", dismiss: "忽略" };
const states: Record<string, string> = { OPEN: "待处理", RESOLVED: "已解除", CONVERTED: "已转办", DISMISSED: "已忽略" };
const page = ref<M["ForecastPage"]>();
const detail = ref<M["ForecastDetail"]>();
const current = computed(() => detail.value?.current);
const sample = ref<Warning>();
const mode = ref("");
const reason = ref("");
const priority = ref("");
const work = ref<M["PmWork"]>({ title: "", level: "", hours: 0, cost: 0, permits: [], parts: [] });
const message = ref("");
const error = ref("");
const busy = ref(false);
let generation = 0;
let operation = "";
function reset() {
  page.value = undefined;
  detail.value = undefined;
  sample.value = undefined;
  mode.value = "";
  message.value = "";
  error.value = "";
}
function title(row: Warning) {
  const t = row.evidence?.trace;
  return [t?.title, t?.key?.code, t?.key?.point ?? "单测点"].filter(Boolean).join(" · ");
}
function begin(action: string) {
  operation = crypto.randomUUID();
  mode.value = action;
  reason.value = "";
  priority.value = "";
  work.value = { title: current.value ? title(current.value) : "", level: "", hours: 0, cost: 0, permits: [], parts: [] };
}
async function load(id?: string, action?: string) {
  const ticket = ++generation;
  const selected = current.value;
  const command = action && selected?.version != null ? {
    operation, version: selected.version, reason: action === "dismiss" ? reason.value : undefined,
    work: action === "dismiss" ? undefined : structuredCloneWork(),
    priority: action === "backlog" ? priority.value : undefined,
  } : undefined;
  reset();
  if (!allowed.value) { busy.value = false; return; }
  busy.value = true;
  let submitted = false;
  try {
    if (action && id && command) {
      const result = await unwrap(await client.POST("/api/v1/pm/forecasts/{id}/actions/{action}", {
        params: { path: { id, action } }, body: command,
      }));
      if (ticket !== generation) return;
      if (result.current?.id !== id || result.current.version !== command.version + 1) throw new Error("办理结果待核实");
      submitted = true;
    }
    const data = await unwrap(await client.GET("/api/v1/pm/forecasts", {
      params: { query: { equipment: props.equipment } }, cache: "no-store",
    }));
    if (ticket !== generation) return;
    if (typeof data.enabled !== "boolean" || !Array.isArray(data.rows)) throw new Error("预测状态未确认");
    const rows = data.rows.filter(r => (!props.equipment || r.evidence?.trace?.key?.equipment === props.equipment)
      && (!props.installation || r.evidence?.trace?.key?.installation === props.installation));
    const target = id ?? rows[0]?.id;
    if (target) {
      if (!rows.some(r => r.id === target)) throw new Error("当前范围内找不到该预警");
      const fresh = await unwrap(await client.GET("/api/v1/pm/forecasts/{id}", {
        params: { path: { id: target } }, cache: "no-store",
      }));
      if (ticket !== generation) return;
      if (fresh.current?.id !== target || fresh.enabled !== data.enabled ||
          fresh.current.version !== rows.find(r => r.id === target)?.version ||
          (command && fresh.current.version !== command.version + 1)) throw new Error("状态已变化，请刷新");
      detail.value = fresh;
      sample.value = fresh.current;
    }
    page.value = { ...data, rows };
    if (submitted) message.value = "办理结果已重新读取";
  } catch (cause) {
    if (ticket === generation) error.value = (submitted ? "已提交，回读失败。请刷新再核实。" : "") + errorMessage(cause);
  } finally {
    if (ticket === generation) busy.value = false;
  }
}
function structuredCloneWork() {
  return { ...work.value, permits: [...work.value.permits], parts: work.value.parts.map(p => ({ ...p })) };
}
watch([() => auth.user, () => props.equipment, () => props.installation, () => props.selected],
  () => { void load(props.selected); }, { immediate: true, deep: true, flush: "sync" });
onBeforeUnmount(() => { generation++; });
</script>

<template>
  <section
    v-if="allowed"
    class="forecast"
    aria-label="设备状态预测"
    :aria-busy="busy"
  >
    <header>
      <h2>设备状态预测</h2>
      <button
        :disabled="busy"
        @click="load(current?.id ?? selected)"
      >
        刷新
      </button>
      <span v-if="page">{{ page.enabled ? "预测已开启" : "预测已关闭，仅查历史。巡检预警照常运行。" }}</span>
    </header>
    <p
      v-if="busy"
      role="status"
    >
      正在核实预测记录…
    </p>
    <p
      v-if="error"
      role="alert"
    >
      {{ error }}
    </p>
    <p
      v-if="message"
      role="status"
    >
      {{ message }}
    </p>
    <p v-if="page && !page.rows?.length">
      当前范围没有预测预警。
    </p>
    <div
      v-if="page?.rows?.length"
      class="scroll"
    >
      <table>
        <thead><tr><th>测量项目与测点</th><th>最后读数</th><th>预计触限</th><th>状态</th></tr></thead>
        <tbody>
          <tr
            v-for="r in page.rows"
            :key="r.id"
          >
            <td>
              <button
                :aria-pressed="r.id === current?.id"
                @click="load(r.id)"
              >
                {{ title(r) }}
              </button>
            </td>
            <td>{{ r.evidence?.trace?.samples?.at(-1)?.value }} {{ r.evidence?.trace?.key?.unit }}</td>
            <td>{{ formatDateTime(r.evidence?.estimate?.crossing, "—") }}</td>
            <td>{{ states[r.status ?? ""] }}</td>
          </tr>
        </tbody>
      </table>
    </div>
    <article v-if="detail && current && sample?.evidence">
      <h3>{{ title(current) }}</h3>
      <p>
        <RouterLink :to="'/asset/equipments/' + current.evidence?.trace?.key?.equipment">
          设备一页通
        </RouterLink>
        · {{ states[current.status ?? ""] }} {{ current.reason }}
        <RouterLink
          v-if="current.resultId"
          :to="current.resultType === 'WO'
            ? '/maint/work-orders/' + current.resultId : '/pm/backlog/' + current.resultId"
        >
          {{ current.resultType === "WO" ? "查看预防性维护工单" : "查看停机待办" }}
        </RouterLink>
      </p>
      <label>预测与处理历史
        <select v-model="sample">
          <option
            v-for="entry in detail.history"
            :key="entry.version"
            :value="entry"
          >
            第 {{ (entry.version ?? 0) + 1 }} 版 · {{ formatDateTime(entry.updated) }} · {{ states[entry.status ?? ""] }}
          </option>
        </select>
      </label>
      <p v-if="sample.evidence.estimate">
        {{ sample.evidence.trace?.samples?.length }} 笔 · 每天变化 {{ sample.evidence.estimate.slope?.toFixed(4) }}
        · 同向 {{ sample.evidence.estimate.consistency?.toFixed(1) }}%
        · 预计 {{ formatDateTime(sample.evidence.estimate.crossing) }} 到达{{ sample.evidence.estimate.side === "HIGH" ? "上" : "下" }}限
        {{ sample.evidence.estimate.limit }} {{ sample.evidence.trace?.key?.unit }}
      </p>
      <ForecastTrend :evidence="sample.evidence" />
      <details>
        <summary>测量原件 · 检查项版本 {{ sample.evidence.trace?.key?.revision }}</summary>
        <ul>
          <li
            v-for="p in sample.evidence.trace?.samples"
            :key="p.recordId"
          >
            <RouterLink
              v-if="p.careUnit"
              :to="{ path: auth.can('inspection:care:record') ?
                '/inspection/care/' + p.careUnit : '/inspection/care-units', query: { batch: p.recordId } }"
            >
              {{ formatDateTime(p.at) }} · 特护原件
            </RouterLink>
            <RouterLink
              v-else
              :to="'/inspection/records/' + p.recordId"
            >
              {{ formatDateTime(p.at) }}
            </RouterLink>
            · {{ p.value }} {{ sample.evidence.trace?.key?.unit }}
          </li>
        </ul>
      </details>
      <template v-if="sample.version === current.version && detail.enabled">
        <div class="bar">
          <button
            v-for="action in detail.availableActions"
            :key="action"
            @click="begin(action)"
          >
            {{ labels[action] }}
          </button>
        </div>
        <p v-if="current.status === 'OPEN' && !detail.availableActions?.length">
          当前无可办动作，请核实最新测量、安装和办理权限。
        </p>
        <p v-if="detail.availableActions?.length === 1 && detail.availableActions.includes('dismiss')">
          转单前须有当前有效预测、同次安装及相应办理权限。
        </p>
        <form
          v-if="mode && detail.availableActions?.includes(mode)"
          @submit.prevent="load(current?.id, mode)"
        >
          <label v-if="mode === 'dismiss'">忽略原因 <textarea
            v-model.trim="reason"
            required
            maxlength="500"
          /></label>
          <template v-else>
            <WorkFields v-model="work" />
            <label v-if="mode === 'backlog'">优先级编码 <input
              v-model.trim="priority"
              required
              maxlength="40"
            ></label>
            <p v-if="mode === 'backlog' && !work.stop">
              请指定停机条件。
            </p>
            <p v-if="mode === 'order' && work.stop">
              需要停机时请加入停机待办。
            </p>
          </template>
          <button
            type="submit"
            :disabled="busy || (mode === 'dismiss' ? !reason : mode === 'order' ? !!work.stop : !work.stop)"
          >
            确认{{ labels[mode] }}
          </button>
          <button
            type="button"
            @click="mode = ''"
          >
            取消
          </button>
        </form>
      </template>
    </article>
  </section>
  <p v-else>
    没有状态预测或原件查看权限。
  </p>
</template>

<style scoped>
.forecast { margin-block: 16px; padding: 16px; border: 1px solid var(--el-border-color); background: var(--el-bg-color); }
header, .bar, :deep(.bar) { display: flex; align-items: center; flex-wrap: wrap; gap: 12px; margin-block: 10px; }
h2 { margin: 0; font-size: 18px; }
.scroll { overflow: auto; max-height: 320px; }
table { border-collapse: collapse; width: 100%; }
td, th { text-align: left; padding: 8px; border-bottom: 1px solid var(--el-border-color); white-space: nowrap; }
button[aria-pressed=true] { font-weight: bold; text-decoration: underline; }
button { cursor: pointer; padding: 5px 9px; }
article { margin-top: 16px; }
[role=alert] { color: var(--el-color-danger); }
</style>
