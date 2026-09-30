<script setup lang="ts">
import { computed, ref } from "vue";
import { useQuery } from "@tanstack/vue-query";
import { useAuthStore } from "@/app/stores/auth";
import { searchDocuments, rebuildSearch, searchRebuild } from "@/api/search";
import { errorMessage } from "@/api/problem";
import { highlightParts } from "../highlight";
const auth = useAuthStore();
const text = ref("");
const typeText = ref("");
const request = ref({ q: "", types: [] as string[], page: 0 });
const result = useQuery({
  queryKey: computed(() => ["search", request.value]),
  queryFn: () => searchDocuments(request.value.q, request.value.types, request.value.page),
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
function search(page = 0): void {
  request.value = {
    q: text.value.trim(),
    types: typeText.value
      .split(",")
      .map((s) => s.trim())
      .filter(Boolean),
    page,
  };
}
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
    <form
      class="tool-toolbar"
      @submit.prevent="search()"
    >
      <el-input
        v-model="text"
        aria-label="检索词"
        placeholder="检索词"
        clearable
      /><el-input
        v-model="typeText"
        aria-label="单据类型"
        placeholder="单据类型（编码，逗号分隔）"
      /><el-button
        native-type="submit"
        type="primary"
        :loading="result.isFetching.value"
      >
        检索
      </el-button>
    </form>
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
    <el-empty
      v-if="result.data.value?.items?.length === 0"
      description="没有可访问的匹配结果"
    />
    <div
      v-for="hit in result.data.value?.items"
      :key="`${hit.docType}:${hit.docId}`"
      class="search-row"
    >
      <h2>{{ hit.title }}</h2>
      <div class="font-mono">
        {{ hit.docType }} · {{ hit.docId }}
      </div>
      <p>
        <template
          v-for="(part, index) in highlightParts(hit.highlightedSnippet ?? hit.snippet ?? '')"
          :key="index"
        >
          <mark v-if="part.marked">{{ part.text }}</mark><span v-else>{{ part.text }}</span>
        </template>
      </p>
    </div>
    <el-pagination
      v-if="result.data.value"
      :current-page="request.page + 1"
      :page-size="20"
      :total="result.data.value.total ?? 0"
      layout="prev, pager, next"
      @current-change="(page: number) => search(page - 1)"
    />
  </section>
</template>
<style scoped>
.search-row {
  padding: 16px 0;
  border-bottom: 1px solid var(--c-line);
}
h2 {
  font-size: 16px;
  margin: 0 0 8px;
}
mark {
  background: var(--c-warn-bg);
  color: var(--c-text);
}
p {
  overflow-wrap: anywhere;
}
</style>
