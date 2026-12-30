<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { useQuery } from "@tanstack/vue-query";
import { client, unwrap } from "@/api/client";
import type { components } from "@/api/generated/schema";
import { errorMessage } from "@/api/problem";
import { localRegisteredRoute } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";
import { isAssetId } from "../use-ledger-filters";

const auth = useAuthStore();
const route = useRoute();
const router = useRouter();
type Group = components["schemas"]["QualityGroup"];
type Metric = NonNullable<components["schemas"]["QualityDevice"]["issues"]>[number];
const labels: Record<Metric, string> = {
  ALL: "实物", REQUIRED: "缺必填", TEMPLATE: "模板待核", REGISTRATION: "缺登记",
  ASSESSMENT: "A级未评估", LABEL: "A/B未制签", UNVERIFIED: "未核对", DIFFERENCE: "有差异",
};
const metrics = Object.keys(labels) as Metric[];
const selected = computed(() => {
  const { unit, category, issue, page } = route.query;
  const metric = metrics.find(key => key === issue) ?? "ALL";
  const index = Number(page);
  return {
    unitId: isAssetId(unit) ? unit : undefined, unassigned: unit === "none",
    classId: isAssetId(category) ? category : undefined, metric,
    page: Number.isSafeInteger(index) && index > 0 ? index : 1, size: 20,
  };
});
const revision = ref(0);
watch(() => auth.user, () => { revision.value++; }, { deep: true, flush: "sync" });
const allowed = computed(() => !!auth.user?.id &&
  ["asset:quality:view", "asset:equipment:view", "asset:location:view", "asset:class:view"].every(p => auth.can(p)));
const result = useQuery({
  queryKey: computed(() => ["asset", "quality", auth.user?.id, revision.value, selected.value] as const),
  enabled: allowed, refetchOnMount: "always",
  queryFn: async ({ signal, queryKey }) => {
    const query = queryKey[4];
    const data = await client.GET("/api/v1/asset/quality", { params: { query }, signal, cache: "no-store" }).then(unwrap);
    if (!Array.isArray(data.groups) || !Array.isArray(data.devices?.items) || data.devices.page !== query.page
      || data.devices.size !== query.size || data.devices.total == null) throw new Error("完整度回执不完整，请重新读取。");
    return data;
  },
});
const report = computed(() => allowed.value && result.isSuccess.value && !result.isFetching.value
  && !result.isPaused.value ? result.data.value : undefined);
function variance(group: Group) {
  const verified = (group.total ?? 0) - (group.counts?.UNVERIFIED ?? 0);
  if (verified <= 0) return "—";
  return ((group.counts?.DIFFERENCE ?? 0) * 100 / verified).toFixed(1) + "%";
}
function drill(row: Group, issue: Metric) {
  if (!isAssetId(row.classId)) return;
  void router.push({ query: { unit: row.unitId ?? "none", category: row.classId, issue } });
}
function narrow(row: Group, dimension: "unit" | "category") {
  const group = dimension === "unit" ? { unit: row.unitId ?? "none" } : { category: row.classId };
  void router.push({ query: { ...group, issue: selected.value.metric } });
}
function jump(page: number) {
  void router.push({ query: { ...route.query, page } });
}
function detail(id?: string) {
  return isAssetId(id) ? localRegisteredRoute("/asset/equipments/" + id) : undefined;
}
</script>
<template>
  <section
    class="tool-page quality"
    data-page-code="asset.quality.report"
  >
    <header class="tool-heading">
      <h1 class="page-heading">
        主数据完整度
      </h1>
      <el-button
        :disabled="!allowed || result.isFetching.value"
        @click="result.refetch()"
      >
        刷新
      </el-button>
    </header>
    <p>当前可见装置与子类，按实物计数。点击数量查明细。进度按当前安装最近一次正式核对统计。差异率为有差异台数占已核对台数的比例，尚无核对时显示横线。</p>
    <router-link
      v-if="selected.classId || selected.unitId || selected.unassigned"
      to="/asset/quality"
    >
      返回全部分组
    </router-link>
    <p
      v-if="!allowed"
      role="alert"
    >
      请核实完整度、设备、位置和分类查看权限。
    </p>
    <p
      v-else-if="result.isError.value"
      role="alert"
    >
      {{ errorMessage(result.error.value) }}
    </p>
    <p v-else-if="result.isPaused.value">
      连接中断，恢复后请刷新。
    </p>
    <p v-else-if="!report">
      正在重新核对可见范围…
    </p>
    <template v-else>
      <div class="scroll">
        <table>
          <thead>
            <tr>
              <th>装置 / 子类</th><th>核对进度</th><th>差异率</th><th>缺字段</th>
              <th
                v-for="key in metrics"
                :key="key"
              >
                {{ labels[key] }}
              </th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="group in report.groups"
              :key="(group.unitId ?? '') + group.classId"
            >
              <th>
                <button @click="narrow(group, 'unit')">
                  {{ group.unitName ?? '未装机' }}
                </button>
                /
                <button @click="narrow(group, 'category')">
                  {{ group.className }}
                </button>
              </th>
              <td>{{ (group.total ?? 0) - (group.counts?.UNVERIFIED ?? 0) }} / {{ group.total }}</td>
              <td>{{ variance(group) }}</td>
              <td>{{ group.missingFields }}</td>
              <td
                v-for="key in metrics"
                :key="key"
              >
                <button
                  :aria-label="[group.unitName,group.className,labels[key]].join(' ')"
                  @click="drill(group, key)"
                >
                  {{ key === 'ALL' ? group.total : group.counts?.[key] ?? 0 }}
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <p v-if="!report.groups?.length">
        当前范围暂无分组。
      </p>
      <label>下钻条件
        <select
          :value="selected.metric"
          @change="router.push({ query: { ...route.query, issue: ($event.target as HTMLSelectElement).value, page: 1 } })"
        >
          <option
            v-for="metric in metrics"
            :key="metric"
            :value="metric"
          >{{ labels[metric] }}</option>
        </select>
      </label>
      <h2>{{ labels[selected.metric] }} · {{ report.devices?.total }} 台</h2>
      <table v-if="report.devices?.items?.length">
        <thead><tr><th>编码</th><th>名称</th><th>位号</th><th>缺字段</th><th>需要核对</th></tr></thead>
        <tbody>
          <tr
            v-for="item in report.devices.items"
            :key="item.id"
          >
            <td>
              <router-link
                v-if="detail(item.id)"
                :to="detail(item.id) ?? ''"
              >
                {{ item.equipCode }}
              </router-link>
              <span v-else>{{ item.equipCode }}</span>
            </td>
            <td>{{ item.name }}</td><td>{{ item.tagNo ?? '未安装' }}</td><td>{{ item.missingFields }}</td>
            <td>{{ item.issues?.map(key => labels[key]).join('、') || '—' }}</td>
          </tr>
        </tbody>
      </table>
      <p v-else>
        该分组和条件下没有可见实物。
      </p>
      <footer>
        <el-button
          :disabled="selected.page === 1"
          @click="jump(selected.page - 1)"
        >
          上一页
        </el-button>
        第 {{ selected.page }} 页
        <el-button
          :disabled="selected.page * selected.size >= (report.devices?.total ?? 0)"
          @click="jump(selected.page + 1)"
        >
          下一页
        </el-button>
      </footer>
    </template>
  </section>
</template>
<style scoped>
.quality { padding: 18px; min-width: 0; }
.scroll { overflow-x: auto; }
table { width: 100%; border-collapse: collapse; margin: 16px 0; font-variant-numeric: tabular-nums; }
td, th { text-align: left; border-bottom: 1px solid var(--c-line); padding: 10px; }
.scroll th { white-space: nowrap; }
button:not(.el-button) { color: inherit; border: 0; background: transparent; cursor: pointer; text-decoration: underline; }
footer { display: flex; align-items: center; gap: 12px; }
</style>
