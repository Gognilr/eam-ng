<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { useRoute } from "vue-router";
import { useQuery, useQueryClient } from "@tanstack/vue-query";
import { useAuthStore } from "@/app/stores/auth";
import { searchDocuments, rebuildSearch, searchRebuild } from "@/api/search";
import { ApiError, errorMessage } from "@/api/problem";
import PageList from "@/components/PageList/PageList.vue";
import SearchForm from "@/components/SearchForm/SearchForm.vue";
import DataTable from "@/components/DataTable/DataTable.vue";
import { highlightParts } from "../highlight";
import { hitRoute } from "../hit-route";

const auth = useAuthStore();
const route = useRoute();
const cache = useQueryClient();
// hardcode-ok: 当前检索接口固定返回 20 条分页，和 api/search.ts 保持一致。
const pageSize = 20;
type SearchState = {
  filters: { query: string; types: string };
  request: { q: string; types: string[]; page: number };
};
// 返回时分别恢复输入稿和已提交条件。仅使用当前会话内存；不把检索词写入地址或本地存储。
const entryType = () => route.query.types === "EQUIPMENT" ? "EQUIPMENT" : "";
const scope = ref(entryType());
const stateKey = () => ["search-ui", scope.value] as const;
const fresh = (): SearchState => ({
  filters: { query: "", types: scope.value }, request: { q: "", types: [], page: 0 },
});
const initial = cache.getQueryData<SearchState>(stateKey()) ?? fresh();
const filters = ref(initial.filters);
const request = ref(initial.request);
let sameSession = true;
function saveEntry(): void {
  if (sameSession) cache.setQueryData<SearchState>(stateKey(), {
    filters: { ...filters.value }, request: { ...request.value, types: [...request.value.types] },
  });
}
function restore(state: SearchState): void {
  filters.value = { ...state.filters };
  request.value = { ...state.request, types: [...state.request.types] };
}
watch(() => auth.user, () => {
  sameSession = false;
  restore(fresh());
}, { deep: true, flush: "sync" });
// 两个入口共用路由组件。离开检索页时由卸载钩子保存，不误切范围。
watch(() => route.name === "search" ? entryType() : undefined, (next) => {
  if (next === undefined || next === scope.value) return;
  saveEntry();
  scope.value = next;
  restore((sameSession && cache.getQueryData<SearchState>(stateKey())) || fresh());
}, { flush: "sync" });
onBeforeUnmount(saveEntry);
const result = useQuery({
  queryKey: computed(() => ["search", scope.value, request.value] as const),
  queryFn: ({ queryKey: [, , criteria], signal }) => searchDocuments(criteria.q, criteria.types, criteria.page, signal),
  enabled: computed(() => Boolean(request.value.q.trim())),
  staleTime: 0,
});
const rebuildActor = computed(() => auth.can("sys:search:admin") ? auth.user?.id : undefined);
const rebuildId = ref("");
const actionError = ref("");
const busy = ref(false);
const unsureAcceptance = ref(false);
let rebuildEpoch = 0;
watch(rebuildActor, () => {
  rebuildEpoch++;
  rebuildId.value = "";
  actionError.value = "";
  busy.value = false;
  unsureAcceptance.value = false;
}, { flush: "sync" });
onBeforeUnmount(() => { rebuildEpoch++; });
const rebuild = useQuery({
  queryKey: computed(() => ["search-rebuild", rebuildActor.value, rebuildId.value] as const),
  queryFn: async ({ queryKey: [, actor, id], signal }) => {
    if (!actor || !id) throw new Error("请先核对重建任务。");
    const row = await searchRebuild(id, signal);
    if (row?.id !== id || !row.status || !["RUNNING", "DONE", "FAILED"].includes(row.status)) {
      throw new Error("重建状态与当前任务不符。");
    }
    return row;
  },
  enabled: computed(() => Boolean(rebuildActor.value && rebuildId.value)),
  refetchInterval: (query) => (query.state.status === "success" && query.state.data?.status === "RUNNING" ? 2000 : false),
  staleTime: 0,
  gcTime: 0,
});
const rebuildResult = computed(() =>
  rebuildActor.value && rebuildId.value && rebuild.isSuccess.value && !rebuild.isPaused.value && !rebuild.isFetching.value
    && rebuild.data.value?.id === rebuildId.value ? rebuild.data.value : undefined,
);
const mayStartRebuild = computed(() => Boolean(rebuildActor.value && !busy.value && !unsureAcceptance.value
  && (!rebuildId.value || rebuildResult.value?.status === "DONE" || rebuildResult.value?.status === "FAILED")));
function rereadRebuild(): void {
  if (rebuildActor.value && rebuildId.value && rebuild.isError.value && !rebuild.isFetching.value && !rebuild.isPaused.value) {
    void rebuild.refetch();
  }
}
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
const expiredPage = computed(() => {
  const current = data.value;
  const page = request.value.page;
  const total = current?.total;
  return page > 0 && current?.page === page && current.size === pageSize
    && Array.isArray(current.items) && current.items.length === 0
    && typeof total === "number" && Number.isSafeInteger(total) && total >= 0 && page * pageSize >= total;
});
function retrySearch(): void {
  if (request.value.q && result.isError.value && !result.isFetching.value && !result.isPaused.value) {
    void result.refetch();
  }
}
const emptyText = computed(() => {
  if (!request.value.q) return "输入设备编码、位号或名称开始检索。";
  if (result.isPaused.value) return "网络已断开，恢复连接后再检索。";
  if (result.isFetching.value) return "正在检索…";
  if (result.isError.value) return "检索失败，尚未确认这一页的结果。";
  if (expiredPage.value) return "本页已超出当前有权结果的范围。";
  if (!data.value) return "尚未确认检索结果。";
  return "没有可访问的匹配结果，请更换检索词或单据类型。";
});
const rows = computed(() =>
  (data.value?.items ?? []).map((hit) => ({
    id: `${hit.docType}:${hit.docId}`,
    title: hit.title || hit.docId || "未命名",
    detailRoute: hitRoute(hit),
    docType: hit.docType === "EQUIPMENT" ? "设备" : hit.docType === "KB_DOC" ? "受控资料" : hit.docType === "WO" ? "故障案例" : hit.docType ?? "",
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
  if (!mayStartRebuild.value) return;
  const intent = rebuildEpoch;
  busy.value = true;
  rebuildId.value = "";
  actionError.value = "";
  try {
    const receipt = await rebuildSearch();
    if (intent !== rebuildEpoch) return;
    if (!receipt.id?.trim()) throw new Error("未收到重建编号。");
    rebuildId.value = receipt.id;
  } catch (error) {
    if (intent !== rebuildEpoch) return;
    // POST 响应丢失可能已经入队。没有任务号不能可靠读回，本页不再重发。
    if (error instanceof ApiError && [400, 401, 403, 404, 409, 422].includes(error.status)) {
      actionError.value = errorMessage(error);
    } else {
      unsureAcceptance.value = true;
      actionError.value = "未能确认重建是否受理，此页不会重复发起，请先核对。";
    }
  } finally {
    if (intent === rebuildEpoch) busy.value = false;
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
        v-if="rebuildActor"
        :loading="busy"
        :disabled="!mayStartRebuild"
        @click="startRebuild"
      >
        重建索引
      </el-button>
    </header>
    <PageList
      title="检索结果"
      heading-level="h2"
      :page="request.page + 1"
      :page-size="pageSize"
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
        v-if="result.error.value"
        type="error"
        :closable="false"
        :title="errorMessage(result.error.value)"
      />
      <el-button
        v-if="request.q && result.isError.value && !result.isFetching.value && !result.isPaused.value"
        text
        @click="retrySearch"
      >
        重试当前检索
      </el-button>
      <section
        v-if="rebuildActor && (rebuildId || actionError)"
        aria-label="索引重建回执"
      >
        <p
          v-if="actionError"
          role="alert"
        >
          {{ actionError }}
        </p>
        <template v-else-if="rebuildId">
          <p
            v-if="rebuild.isError.value || rebuild.isPaused.value"
            role="status"
          >
            重建状态暂未确认，请先核对原任务，不要重复发起。
          </p>
          <p
            v-else-if="rebuildResult?.status === 'DONE'"
            role="status"
          >
            {{ rebuildResult.indexedCount == null ? "重建完成，未提供索引条数。" : "重建完成：" + rebuildResult.indexedCount + " 条索引记录" }}
          </p>
          <p
            v-else-if="rebuildResult?.status === 'FAILED'"
            role="alert"
          >
            服务器报告本次重建失败。
          </p>
          <p
            v-else
            role="status"
          >
            {{ rebuildResult?.status === "RUNNING" ? "索引正在重建。" : "已受理，正在核对执行状态。" }}
          </p>
          <el-button
            v-if="rebuild.isError.value && !rebuild.isFetching.value && !rebuild.isPaused.value"
            text
            @click="rereadRebuild"
          >
            重读本次重建状态
          </el-button>
        </template>
      </section>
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
      <el-button
        v-if="expiredPage"
        text
        @click="changePage(1)"
      >
        返回第一页
      </el-button>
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
