<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { client, unwrap } from "@/api/client";
import { errorMessage } from "@/api/problem";
import type { components } from "@/api/generated/schema";
import { useAuthStore } from "@/app/stores/auth";
import { formatDateTime } from "@/utils/date-time";

type M = components["schemas"];
type Group = "config" | "module" | "integration";
type Row = (M["SwitchOption"] | M["ModuleOption"] | M["IntegrationOption"]) & {
  group: Group; code: string; version: number; enabled: boolean;
};
const auth = useAuthStore();
const groups: Record<Group, string> = {
  config: "sys:config:edit", module: "ops:module:toggle", integration: "ops:integration:edit",
};
const names: Record<Group, string> = { config: "功能", module: "模块", integration: "集成" };
const expected: Record<Group, string[]> = {
  config: ["pm.condition-forecast", "inspection.missed-penalty", "specialty.se-overdue-ban"],
  module: ["permit", "submission", "hazard.risk", "hazard.act"],
  integration: ["U8", "ACCESS_CONTROL", "VIDEO", "DINGTALK"],
};
const modes: Record<string, string> = { NONE: "不对接", FILE: "文件交换", ICC_API: "ICC 接口" };
const state: Record<string, string> = { OK: "正常", UNKNOWN: "尚未验证", DEGRADED: "降级", DOWN: "不可用" };
const rows = ref<Row[]>([]);
const selected = ref<Row>();
const report = ref<M["ForecastBacktest"]>();
const busy = ref(false);
const reason = ref("");
const result = ref("");
const errors = ref<string[]>([]);
const visible = computed(() => Object.values(groups).some(p => auth.can(p)));
let generation = 0;
function allowed(row: Row) {
  return auth.can(groups[row.group]) && row.availableActions?.includes(row.enabled ? "disable" : "enable");
}
async function fetchRows(group: Group): Promise<Row[]> {
  const options = { cache: "no-store" } as const;
  const list = group === "module" ? await unwrap(await client.GET("/api/v1/feature/modules/switches", options))
    : group === "integration" ? await unwrap(await client.GET("/api/v1/integration/switches", options))
      : await unwrap(await client.GET("/api/v1/config/switches", options));
  const seen = new Set<string>();
  return list.map(v => {
    if (!v.code || !expected[group].includes(v.code) || typeof v.enabled !== "boolean" ||
        v.version == null || !Number.isSafeInteger(v.version) || seen.has(v.code)) throw new Error("开关回执不完整");
    seen.add(v.code);
    return { ...v, group, code: v.code, version: v.version, enabled: v.enabled };
  });
}
async function reload(previous?: Row, notice = "") {
  const ticket = ++generation;
  rows.value = [];
  selected.value = undefined;
  report.value = undefined;
  reason.value = "";
  result.value = "";
  errors.value = [];
  busy.value = true;
  const loaded: Row[] = [];
  const failures: string[] = [];
  for (const group of Object.keys(groups) as Group[]) {
    if (ticket !== generation) return;
    if (!auth.can(groups[group])) continue;
    try {
      const part = await fetchRows(group);
      loaded.push(...part);
      if (expected[group].some(code => !part.some(r => r.code === code))) failures.push(names[group] + "有配置未登记，缺失项状态无法确认。");
    } catch {
      failures.push(names[group] + "状态未能读取，请核实当前授权或稍后刷新。");
    }
  }
  if (ticket !== generation) return;
  if (previous) {
    const actual = loaded.find(r => r.code === previous.code && r.group === previous.group);
    if (!actual || actual.enabled === previous.enabled || actual.version !== previous.version + 1) {
      failures.push("变更后状态或版本未能核实，请重新读取后再办理。");
    } else result.value = actual.name + (actual.enabled ? "已开启" : "已关闭") + "，已回读版本 " + actual.version;
  } else result.value = notice;
  rows.value = loaded;
  errors.value = failures;
  busy.value = false;
}
function select(row: Row) {
  if (busy.value || !allowed(row)) return;
  selected.value = row;
  reason.value = "";
  report.value = undefined;
  result.value = "";
}
async function apply() {
  const row = selected.value;
  if (!row || busy.value || !allowed(row)) return;
  const { code, version, enabled, group } = row;
  if (group === "module" && !reason.value) return;
  const ticket = generation;
  const params = { path: { code } };
  const body = { enabled: !enabled, version };
  busy.value = true;
  try {
    if (group === "config") await unwrap(await client.PUT("/api/v1/config/feature-flags/{code}", { params, body }));
    else if (group === "integration") await unwrap(await client.PUT("/api/v1/integration/switches/{code}", { params, body }));
    else {
      const request = { params, body: { reason: reason.value, version } };
      if (enabled) await unwrap(await client.POST("/api/v1/feature/modules/{code}/actions/disable", request));
      else await unwrap(await client.POST("/api/v1/feature/modules/{code}/actions/enable", request));
    }
    if (ticket === generation) await reload(row);
  } catch (err) {
    if (ticket !== generation) return;
    await reload();
    if (generation === ticket + 1) errors.value.push("未确认变更，已尝试重新读取。" + errorMessage(err));
  }
}
async function backtest(confirm: boolean) {
  if (busy.value || !auth.can(groups.config)) return;
  const ticket = generation;
  const saved = report.value;
  busy.value = true;
  selected.value = undefined;
  result.value = "";
  report.value = undefined;
  try {
    if (confirm && saved?.availableActions?.includes("confirm") && reason.value) {
      await unwrap(await client.POST("/api/v1/pm/forecasts/validation", { body: {
        version: saved.version, fingerprint: saved.fingerprint, reason: reason.value,
      } }));
      if (ticket === generation) await reload(undefined, "回测复核已记录，预测仍关闭。");
    } else {
      const data = await unwrap(await client.GET("/api/v1/pm/forecasts/backtest", { cache: "no-store" }));
      if (ticket === generation) { report.value = data; reason.value = ""; }
    }
  } catch (err) {
    if (ticket === generation) {
      await reload();
      if (generation === ticket + 1) errors.value.push("回测依据未确认。" + errorMessage(err));
    }
  } finally { if (ticket === generation) busy.value = false; }
}
watch(() => auth.user, () => { void reload(); }, { deep: true, immediate: true, flush: "sync" });
onBeforeUnmount(() => { generation++; });
</script>

<template>
  <section
    v-if="visible"
    aria-label="功能与集成开关"
    :aria-busy="busy"
    class="switches"
  >
    <header>
      <h2>功能与集成开关</h2><button
        :disabled="busy"
        @click="reload()"
      >
        重新读取
      </button>
    </header>
    <p>只显示当前账号有权管理的项目。启用不会给人员授予业务权限。</p>
    <p
      v-if="busy"
      role="status"
    >
      正在核实…
    </p>
    <p
      v-if="result"
      role="status"
    >
      {{ result }}
    </p>
    <p
      v-for="message in errors"
      :key="message"
      role="alert"
    >
      {{ message }}
    </p>
    <form
      v-if="selected"
      @submit.prevent="apply"
    >
      <strong>确认{{ selected.enabled ? "关闭" : "开启" }}{{ selected.name }}</strong>
      <p>{{ selected.condition }}。{{ selected.impact }}</p>
      <label v-if="selected.group === 'module'">启停原因 <input
        v-model.trim="reason"
        maxlength="500"
        required
      ></label>
      <button
        type="submit"
        :disabled="busy || (selected.group === 'module' && !reason)"
      >
        确认变更
      </button>
      <button
        type="button"
        :disabled="busy"
        @click="selected = undefined"
      >
        取消
      </button>
    </form>
    <section
      v-if="report"
      aria-label="预测时间分样回测"
    >
      <h3>按测点留出最后 {{ report.settings?.lead }} 天</h3>
      <p>训练窗口 {{ report.settings?.window }} 天，至少 {{ report.settings?.minimum }} 笔。有效测点组 {{ report.groups }}，实际触限方向 {{ report.hits }}。</p>
      <template v-if="report.groups">
        <p>最早分界 {{ formatDateTime(report.firstSplit) }}，最晚观测 {{ formatDateTime(report.lastEnd) }}</p>
        <table>
          <thead><tr><th>方法</th><th>误报</th><th>漏报</th></tr></thead>
          <tbody>
            <tr><td>Theil–Sen 稳健回归</td><td>{{ report.robust?.falseAlarms }}</td><td>{{ report.robust?.missed }}</td></tr>
            <tr><td>首尾两点直线</td><td>{{ report.simple?.falseAlarms }}</td><td>{{ report.simple?.missed }}</td></tr>
          </tbody>
        </table>
        <p v-if="!report.hits">
          验证期没有实际触限，无法核实漏报，暂不能启用。
        </p>
        <form
          v-if="report.availableActions?.includes('confirm')"
          @submit.prevent="backtest(true)"
        >
          <label>复核意见 <input
            v-model.trim="reason"
            required
            maxlength="500"
          ></label>
          <button
            type="submit"
            :disabled="busy || !reason"
          >
            确认已核实样本与结果
          </button>
        </form>
      </template>
      <p v-else>
        没有满足三个月有效历史和分样条件的可见测点，无法确认。
      </p>
    </section>
    <div class="scroll">
      <table>
        <thead><tr><th>项目</th><th>当前状态</th><th>启停条件及影响</th><th>办理</th></tr></thead>
        <tbody>
          <tr
            v-for="row in rows"
            :key="row.code"
          >
            <td>{{ row.name }}<small>{{ names[row.group] }} · 版本 {{ row.version }}</small></td>
            <td>
              {{ row.enabled ? "已开启" : "已关闭" }}
              <small v-if="'mode' in row && row.mode">{{ modes[row.mode] ?? "档位待核实" }}</small>
              <small v-if="'status' in row && row.status">{{ state[row.status] ?? "状态待核实" }}</small>
            </td>
            <td>{{ row.condition }}<small>{{ row.impact }}</small><strong v-if="row.blocked">{{ row.blocked }}</strong></td>
            <td>
              <button
                v-if="allowed(row)"
                :disabled="busy"
                :data-switch="row.code"
                @click="select(row)"
              >
                {{ row.enabled ? "关闭" : "开启" }}
              </button>
              <button
                v-if="row.code === 'pm.condition-forecast' && !row.enabled &&
                  auth.can('inspection:record:view') && auth.can('asset:equipment:view')"
                :disabled="busy"
                @click="backtest(false)"
              >
                读取回测
              </button>
            </td>
          </tr>
          <tr v-if="auth.can(groups.config)">
            <td>知识问答</td><td>已关闭</td><td>本轮暂缓，仍可检索有权查看的资料。</td><td>暂不可用</td>
          </tr>
        </tbody>
      </table>
    </div>
  </section>
</template>

<style scoped>
.switches { max-width: 1120px; }
.scroll { overflow-x: auto; }
table { border-collapse: collapse; width: 100%; }
th, td { text-align: left; border-bottom: 1px solid var(--el-border-color); padding: 10px; vertical-align: top; }
th, td:first-child, td:nth-child(2) { white-space: nowrap; }
small { display: block; font-size: 13px; color: var(--el-text-color-regular); }
header { display: flex; gap: 12px; align-items: center; }
button, input { padding: 6px; margin: 3px; }
button { white-space: nowrap; cursor: pointer; }
form, section section { padding: 12px; border: 1px solid var(--el-border-color); margin-block: 10px; }
[role=alert] { color: var(--el-color-danger); }
</style>
