<script setup lang="ts">
import { computed, nextTick, ref } from "vue";
import { useQuery } from "@tanstack/vue-query";
import { assetPageSize } from "@/api/asset";
import { getCriticalityHistory } from "@/api/equipment-history";
import type { components } from "@/api/generated/schema";
import { ApiError, httpStatus } from "@/api/problem";
import { localRegisteredRoute } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";
import { formatDateTime } from "@/utils/date-time";
import { assetUuid } from "../history-display";

const props = defineProps<{ equipmentId: string; revision: number; version?: number; historical: boolean }>();
const auth = useAuthStore();
const session = auth.user;
const open = ref(false);
const page = ref(1);
const allowed = computed(() => auth.user === session && auth.can("asset:equipment:view") && auth.can("asset:criticality:edit"));
const dimensions = [
  ["sScore", "安全影响（S）"], ["eScore", "环保影响（E）"], ["pScore", "生产影响（P）"],
  ["mScore", "维修难度与成本（M）"], ["fScore", "故障频率（F）"],
] as const;

// B01 §3.3、Q-554：只取当次保存的展示值。人员、模型和记录版本不进查询缓存。
function assessment(row: components["schemas"]["CriticalityAssessmentRef"]) {
  const { assessedAt, resultLevel, weightedScore, basis } = row;
  return {
    date: typeof assessedAt === "string" ? formatDateTime(assessedAt, "—").split(" ")[0] : "—",
    level: typeof resultLevel === "string" && /^[ABC]$/.test(resultLevel) ? resultLevel : "—",
    weighted: typeof weightedScore === "number" && Number.isFinite(weightedScore) ? weightedScore.toFixed(2) : "—",
    scores: dimensions.map(([key, name]) => ({ name, value: Number.isSafeInteger(row[key]) ? row[key] : "—" })),
    basis: typeof basis === "string" && basis.trim() && !/[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}|[{}]/i.test(basis)
      ? basis : "—",
  };
}

const history = useQuery({
  queryKey: computed(() => ["asset", "equipment", props.equipmentId, "criticality",
    { actor: session?.id, revision: props.revision, version: props.version, page: open.value ? page.value : 0 }] as const),
  enabled: computed(() => open.value && allowed.value),
  queryFn: async ({ queryKey: [, , id, , { page: index }], signal }) => {
    // T12 同时使档案和历史失效。先让父页撤下旧档案，避免为旧实物多发一次请求。
    await nextTick();
    if (signal.aborted || !allowed.value || !open.value || page.value !== index) return null;
    const data = await getCriticalityHistory(id, index, signal);
    const { items, total } = data ?? {};
    if (data?.page !== index || data.size !== assetPageSize || !Array.isArray(items)
      || total == null || !Number.isSafeInteger(total) || total < 0
      || items.length !== Math.min(assetPageSize, Math.max(0, total - (index - 1) * assetPageSize))
      || items.some(row => !assetUuid(row?.id) || row.equipmentId !== id)
      || new Set(items.map(row => assetUuid(row.id))).size !== items.length) return null;
    return { id, index, total, rows: items.map(assessment) };
  },
  retry: false,
  gcTime: 0,
  staleTime: 0,
});
const result = computed(() => {
  const data = history.data.value;
  return allowed.value && open.value && history.isSuccess.value && !history.isPaused.value && !history.isFetching.value
    && data?.id === props.equipmentId && data.index === page.value ? data : undefined;
});
const failure = computed(() => {
  const error = history.error.value;
  if (error instanceof ApiError && error.status === httpStatus.forbidden) return "无查看权限，请核对当前账号。";
  if (error instanceof ApiError && error.status === httpStatus.notFound) return "无可见记录，请返回台账重新选择。";
  return error ? "评估历史读取失败。" : "无法核对本页评估记录，请重新读取。";
});
function toggle() {
  if (!open.value) page.value = 1;
  open.value = !open.value;
}
</script>

<template>
  <section
    v-if="allowed"
    class="panel criticality"
    aria-label="关键性评估历史"
  >
    <header class="tool-heading">
      <h2>关键性评估历史</h2>
      <router-link
        v-if="!historical && localRegisteredRoute('/imports')"
        :to="{ path: '/imports', query: { definition: 'T12_CRITICALITY' } }"
      >
        按当前设备版本 {{ version }} 追加评估
      </router-link>
      <el-button
        :aria-expanded="open"
        @click="toggle"
      >
        {{ open ? '收起评估历史' : '查看评估历史' }}
      </el-button>
    </header>
    <template v-if="open">
      <p class="page-note">
        按评估时的记录展示，当前等级见设备铭牌。<span v-if="historical">记录涵盖这台实物的历次评估，不代表所选安装时的状态。</span>
      </p>
      <p
        v-if="history.isPaused.value || history.isFetching.value || history.isPending.value"
        role="status"
      >
        {{ history.isPaused.value ? '网络已断开，请恢复连接。' : '正在读取评估历史…' }}
      </p>
      <p
        v-else-if="!result"
        role="alert"
      >
        {{ failure }}
        <el-button @click="history.refetch()">
          重试
        </el-button>
      </p>
      <p
        v-else-if="!result.rows.length"
        role="status"
      >
        {{ page === 1 ? '暂无关键性评估记录。请核对设备编码或导入结果。' : '本页暂无记录，请返回第一页核对。' }}
        <el-button
          v-if="page > 1"
          @click="page = 1"
        >
          返回第一页
        </el-button>
      </p>
      <template v-else>
        <div
          v-if="result.total > assetPageSize"
          class="tool-toolbar"
        >
          <span role="status">第 {{ page }} 页，共 {{ result.total }} 条</span>
          <el-button
            :disabled="page === 1"
            @click="page--"
          >
            上一页
          </el-button>
          <el-button
            :disabled="page * assetPageSize >= result.total"
            @click="page++"
          >
            下一页
          </el-button>
        </div>
        <dl
          v-for="(row, index) in result.rows"
          :key="index"
        >
          <div>
            <dt>评估日期</dt><dd>{{ row.date }}</dd>
          </div>
          <div>
            <dt>当次等级</dt><dd>{{ row.level }}</dd>
          </div>
          <div>
            <dt>加权得分</dt><dd>{{ row.weighted }}</dd>
          </div>
          <div
            v-for="score in row.scores"
            :key="score.name"
          >
            <dt>{{ score.name }}</dt><dd>{{ score.value }}</dd>
          </div>
          <div class="basis">
            <dt>定级依据</dt><dd>{{ row.basis }}</dd>
          </div>
        </dl>
      </template>
    </template>
  </section>
</template>

<style scoped>
.criticality { padding: 16px 18px; overflow-wrap: anywhere; }
h2 { margin: 0; font-size: 16px; }
.page-note, dt { color: var(--c-text-2); font-size: 13px; }
dl { display: grid; grid-template-columns: repeat(auto-fit, minmax(112px, 1fr)); gap: 10px; margin: 12px 0 0; padding-top: 12px; border-top: 1px solid var(--c-line); }
dd { margin: 3px 0 0; font-family: var(--font-mono); }
.basis { grid-column: 1 / -1; }
.basis dd { font-family: var(--font-body); white-space: pre-wrap; }
</style>
