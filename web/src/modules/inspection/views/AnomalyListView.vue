<script setup lang="ts">
import { computed, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import PageList from "@/components/PageList/PageList.vue";
import { useAuthStore } from "@/app/stores/auth";
import { inspection, type AnomalyQuery } from "@/api/inspection";
import { formatDateTime } from "@/utils/date-time";
import { pointLabel, sources, statusLabels } from "../anomaly";
import { factoryDayRange, levelLabel } from "../execution-facts";
import { queryPage, queryText } from "../navigation";
import { pageSize, useInspectionRead } from "../requests";

const auth = useAuthStore();
const route = useRoute();
const router = useRouter();
const text = (name: string) => queryText(route.query, name);
const first = ref(text("from"));
const last = ref(text("to"));
const status = ref(text("status"));
const level = ref(text("level"));
const keyword = ref(text("keyword"));
const page = computed(() => queryPage(route.query));
const invalid = ref(false);
const list = useInspectionRead((): AnomalyQuery | undefined => {
  const range = factoryDayRange(text("from"), text("to"));
  if ((text("from") || text("to")) && !range) return;
  const selected = text("level");
  return {
    ...range, page: page.value, size: pageSize, status: text("status") || undefined,
    level: selected === "WARN" || selected === "ALARM" || selected === "URGENT" ? selected : undefined,
    keyword: text("keyword") || undefined, equipmentId: text("equipmentId") || undefined,
    checkItemId: text("checkItemId") || undefined, pointCode: text("pointCode") || undefined,
  };
}, inspection.anomalies);
function apply(clearPoint = false) {
  invalid.value = !!(first.value || last.value) && !factoryDayRange(first.value, last.value);
  if (invalid.value) return;
  const query = { ...(clearPoint ? {} : route.query), page: "1", status: status.value || undefined,
    level: level.value || undefined, keyword: keyword.value.trim() || undefined,
    from: first.value || undefined, to: last.value || undefined };
  if (router.resolve({ query }).fullPath === route.fullPath) list.refresh();
  else void router.replace({ query });
}
</script>

<template>
  <PageList
    title="巡检异常"
    :page="page"
    :page-size="pageSize"
    :total="list.data.value?.total ?? 0"
    @page-change="router.replace({ query: { ...route.query, page: $event } })"
  >
    <template #filters>
      <form
        class="inspection-line"
        @submit.prevent="apply()"
      >
        <label>处置状态 <select v-model="status"><option value="">全部</option>
          <option
            v-for="(label, code) in statusLabels"
            :key="code"
            :value="code"
          >{{ label }}</option>
        </select></label>
        <label>级别 <select v-model="level"><option value="">全部</option>
          <option value="WARN">预警</option><option value="ALARM">报警</option><option value="URGENT">紧急</option>
        </select></label>
        <label>发现日期从 <input
          v-model="first"
          type="date"
        ></label>
        <label>至 <input
          v-model="last"
          type="date"
          :min="first || undefined"
        ></label>
        <input
          v-model="keyword"
          type="search"
          aria-label="异常查询"
          placeholder="单号、检查项或说明"
        >
        <button type="submit">
          查询
        </button>
        <button
          v-if="text('equipmentId')"
          type="button"
          @click="apply(true)"
        >
          取消原实物和测点限定
        </button>
        <RouterLink
          v-if="auth.can('inspection:anomaly:report') && router.hasRoute('inspection.anomaly.report')"
          :to="{ name: 'inspection.anomaly.report', query: route.query }"
        >
          手工上报
        </RouterLink>
      </form>
    </template>
    <p
      v-if="invalid"
      role="alert"
    >
      请完整填写起止日期并核对顺序。
    </p>
    <p
      v-if="list.busy.value"
      role="status"
    >
      正在读取异常…
    </p>
    <p
      v-else-if="list.failure.value"
      role="alert"
    >
      {{ list.failure.value }}
      <button
        type="button"
        @click="list.refresh"
      >
        重试
      </button>
    </p>
    <p v-else-if="!list.data.value?.items?.length">
      当前范围内没有符合条件的异常，请调整筛选。
    </p>
    <div
      v-else
      class="inspection-table"
    >
      <table>
        <thead>
          <tr>
            <th>异常单号</th><th>实物或位置</th><th>检查项与测点</th><th>来源与级别</th>
            <th>发现次数</th><th>末次发现</th><th>最新读数</th><th>状态</th><th>处置或复查期限</th>
          </tr>
        </thead>
        <tbody>
          <tr
            v-for="row in list.data.value.items"
            :key="row.id"
          >
            <td>
              <RouterLink
                v-if="row.id"
                :to="{ name: 'inspection.anomaly.detail', params: { id: row.id }, query: route.query }"
              >
                {{ row.docNo }}
              </RouterLink>
            </td>
            <td>{{ row.targetLabel || "对象名称未授权" }}</td><td>{{ pointLabel(row) }}</td>
            <td>{{ sources[row.source ?? ""] }} · {{ levelLabel(row.level) }}</td>
            <td>{{ row.occurrenceCount }}</td><td>{{ formatDateTime(row.lastFoundAt) }}</td>
            <td>{{ row.latestValue ?? "—" }}</td><td>{{ statusLabels[row.status ?? ""] }}</td>
            <td>
              {{ formatDateTime(row.observeUntil ?? row.handleDeadline) }}
              <strong v-if="row.recheckDue">到期复查</strong><strong v-else-if="row.escalated">曾超时升级</strong>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </PageList>
</template>
