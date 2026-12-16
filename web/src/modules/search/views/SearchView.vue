<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { useRoute } from "vue-router";
import { useQuery, useQueryClient } from "@tanstack/vue-query";
import { useAuthStore } from "@/app/stores/auth";
import { searchDocuments, rebuildSearch, searchRebuild } from "@/api/search";
import { errorMessage } from "@/api/problem";
import PageList from "@/components/PageList/PageList.vue";
import SearchForm from "@/components/SearchForm/SearchForm.vue";
import DataTable from "@/components/DataTable/DataTable.vue";
import { highlightParts } from "../highlight";
import { hitRoute } from "../hit-route";

const auth = useAuthStore();
const route = useRoute();
const cache = useQueryClient();
type SearchState = {
  filters: { query: string; types: string };
  request: { q: string; types: string[]; page: number };
};
// 返回时分别恢复输入稿和已提交条件。仅使用当前会话内存；不把检索词写入地址或本地存储。
const initialType = route.query.types === "EQUIPMENT" ? "EQUIPMENT" : "";
const stateKey = ["search-ui", initialType];
const saved = cache.getQueryData<SearchState>(stateKey);
const filters = ref(saved?.filters ?? { query: "", types: initialType });
const request = ref(saved?.request ?? { q: "", types: [] as string[], page: 0 });
let sameSession = true;
watch(() => auth.user, () => {
  sameSession = false;
  filters.value = { query: "", types: initialType };
  request.value = { q: "", types: [], page: 0 };
}, { deep: true, flush: "sync" });
onBeforeUnmount(() => {
  if (sameSession) cache.setQueryData<SearchState>(stateKey, {
    filters: { ...filters.value }, request: { ...request.value, types: [...request.value.types] },
  });
});
const result = useQuery({
  queryKey: computed(() => ["search", request.value] as const),
  queryFn: ({ queryKey: [, criteria] }) => searchDocuments(criteria.q, criteria.types, criteria.page),
  enabled: computed(() => Boolean(request.value.q.trim())),
  staleTime: 0,
});
const rebuildId = ref("");
const actionError = ref("");
const busy = ref(false);
const rebuild = useQuery({
  queryKey: computed(() => ["search-rebuild", rebuildId.value]),
  queryFn: () => searchRebuild(rebuildId.value),
  enabled: computed(() => Boolean(rebuildId.value)),
  refetchInterval: (query) => (query.state.data?.status === "RUNNING" ? 2000 : false),
});
function submitSearch(value: Record<string, string>): void {
  filters.value = { query: value.query ?? "", types: value.types ?? "" };
  const next = {
    q: filters.value.query.trim(),
    types: filters.value.types
      .split(",")
      .map((s) => s.trim())
      .filter(Boolean),
    page: 0,
  };
  if (next.q && JSON.stringify(next) === JSON.stringify(request.value)) {
    if (!result.isFetching.value) void result.refetch();
  } else request.value = next;
}
function changePage(page: number): void {
  request.value = { ...request.value, page: page - 1 };
}
const data = computed(() => request.value.q && result.isSuccess.value && !result.isPaused.value
  && !result.isFetching.value ? result.data.value : undefined);
const emptyText = computed(() => {
  if (!request.value.q) return "输入设备编码、位号或名称开始检索。";
  if (result.isPaused.value) return "网络已断开，恢复连接后再检索。";
  if (result.isFetching.value) return "正在检索…";
  if (result.isError.value) return "检索失败，请稍后重试。";
  return "没有可访问的匹配结果，请更换检索词或单据类型。";
});
const rows = computed(() =>
  (data.value?.items ?? []).map((hit) => ({
    id: `${hit.docType}:${hit.docId}`,
    title: hit.title || hit.docId || "未命名",
    detailRoute: hitRoute(hit),
    docType: hit.docType === "EQUIPMENT" ? "设备" : hit.docType ?? "",
    docId: hit.docId ?? "",
    snippet: hit.highlightedSnippet ?? hit.snippet ?? "",
  })),
);
const columns = [
  { key: "title", label: "标题" },
  { key: "docType", label: "类型" },
  { key: "docId", label: "编号" },
  { key: "snippet", label: "摘要" },
];
async function startRebuild(): Promise<void> {
  busy.value = true;
  actionError.value = "";
  try {
    rebuildId.value = (await rebuildSearch()).id ?? "";
  } catch (error) {
    actionError.value = errorMessage(error);
  } finally {
    busy.value = false;
  }
}
</script>
<template>
  <section
    class="tool-page"
    data-page-code="search"
  >
    <header class="tool-heading">
      <h1 class="page-heading">
        全文检索
      </h1>
      <el-button
        v-if="auth.user?.permissions?.includes('sys:search:admin')"
        :loading="busy"
        @click="startRebuild"
      >
        重建索引
      </el-button>
    </header>
    <PageList
      title="检索结果"
      heading-level="h2"
      :page="request.page + 1"
      :page-size="20"
      :total="data?.total ?? 0"
      @page-change="changePage"
    >
      <template #filters>
        <SearchForm
          v-model="filters"
          submit-label="检索"
          :fields="[
            { key: 'query', label: '检索词', placeholder: '设备位号、名称、编码等' },
            { key: 'types', label: '单据类型', placeholder: '如 EQUIPMENT，逗号分隔' },
          ]"
          @submit="submitSearch"
        />
      </template>
      <el-alert
        v-if="result.error.value || actionError || rebuild.error.value"
        type="error"
        :closable="false"
        :title="actionError || errorMessage(result.error.value || rebuild.error.value)"
      />
      <p
        v-if="rebuild.data.value"
        class="font-mono"
      >
        重建 {{ rebuild.data.value.status }} · {{ rebuild.data.value.indexedCount ?? "—" }}
      </p>
      <p
        v-if="data"
        role="status"
      >
        可访问结果 {{ data.total }}
      </p>
      <DataTable
        :columns="columns"
        :rows="rows"
        :empty-text="emptyText"
      >
        <template #cell-title="{ row }">
          <router-link
            v-if="row.detailRoute"
            :to="String(row.detailRoute)"
          >
            {{ row.title }}
          </router-link>
          <span v-else>{{ row.title }}</span>
        </template>
        <template #cell-docId="{ value }">
          <span class="font-mono">{{ value }}</span>
        </template>
        <template #cell-snippet="{ row }">
          <template
            v-for="(part, index) in highlightParts(String(row.snippet ?? ''))"
            :key="index"
          >
            <mark v-if="part.marked">{{ part.text }}</mark><span v-else>{{ part.text }}</span>
          </template>
        </template>
      </DataTable>
    </PageList>
  </section>
</template>
<style scoped>
mark {
  background: var(--c-warn-bg);
  color: var(--c-text);
}
p, :deep(.data-table td) { overflow-wrap: anywhere; }
:deep(.data-table th) { white-space: nowrap; }
:deep(.data-table td:nth-child(3)) { max-width: 14em; font-size: 12px; }
</style>
