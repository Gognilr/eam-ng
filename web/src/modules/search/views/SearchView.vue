<script setup lang="ts">
import { computed, ref } from "vue";
import { useQuery } from "@tanstack/vue-query";
import { useAuthStore } from "@/app/stores/auth";
import { searchDocuments, rebuildSearch, searchRebuild } from "@/api/search";
import { errorMessage } from "@/api/problem";
import PageList from "@/components/PageList/PageList.vue";
import SearchForm from "@/components/SearchForm/SearchForm.vue";
import DataTable from "@/components/DataTable/DataTable.vue";
import { highlightParts } from "../highlight";
const auth = useAuthStore();
const filters = ref({ query: "", types: "" });
const request = ref({ q: "", types: [] as string[], page: 0 });
const result = useQuery({
  queryKey: computed(() => ["search", request.value] as const),
  queryFn: ({ queryKey: [, criteria] }) => searchDocuments(criteria.q, criteria.types, criteria.page),
  enabled: computed(() => Boolean(request.value.q.trim())),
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
  request.value = {
    q: filters.value.query.trim(),
    types: filters.value.types
      .split(",")
      .map((s) => s.trim())
      .filter(Boolean),
    page: 0,
  };
}
function changePage(page: number): void {
  request.value = { ...request.value, page: page - 1 };
}
const rows = computed(() =>
  (result.data.value?.items ?? []).map((hit) => ({
    id: `${hit.docType}:${hit.docId}`,
    title: hit.title ?? "",
    docType: hit.docType ?? "",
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
      :total="result.data.value?.total ?? 0"
      @page-change="changePage"
    >
      <template #filters>
        <SearchForm
          v-model="filters"
          submit-label="检索"
          :fields="[
            { key: 'query', label: '检索词', placeholder: '输入检索词' },
            { key: 'types', label: '单据类型', placeholder: '编码，逗号分隔' },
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
      <p v-if="result.data.value">
        可访问结果 {{ result.data.value.total }}
      </p>
      <DataTable
        :columns="columns"
        :rows="rows"
      >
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
p { overflow-wrap: anywhere; }
</style>
