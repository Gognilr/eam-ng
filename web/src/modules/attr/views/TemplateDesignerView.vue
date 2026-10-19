<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useQuery, useQueryClient } from "@tanstack/vue-query";
import { ElMessage } from "element-plus";
import { errorMessage } from "@/api/problem";
import {
  createAttrDraft,
  createAttrTemplate,
  getAttrTemplate,
  listAttrTemplates,
  listDictionaries,
  publishAttrVersion,
  updateAttrDraft,
  type AttrTemplateDetail,
  type AttrTemplateSummary,
} from "@/api/attr";
import type { components } from "@/api/generated/schema";
import { useAuthStore } from "@/app/stores/auth";
import AttrTemplateEditor from "../components/AttrTemplateEditor.vue";
import type { AttributeDefinition } from "../types";

type AttrVersionView = components["schemas"]["AttrVersionView"];
type SaveEvent = {
  metadata: { code: string; name: string; targetKind: string; targetRef?: string; description?: string };
  definition: AttributeDefinition;
};

const auth = useAuthStore();
const queryClient = useQueryClient();
const selectedId = ref("");
const pending = ref(false);
const templatesQuery = useQuery({ queryKey: ["attr", "templates"], queryFn: listAttrTemplates });
const detailQuery = useQuery({
  queryKey: computed(() => ["attr", "template", selectedId.value]),
  queryFn: () => getAttrTemplate(selectedId.value),
  enabled: computed(() => selectedId.value.length > 0),
});
const dictionariesQuery = useQuery({ queryKey: ["config", "dictionaries"], queryFn: listDictionaries });
const templates = computed(() => templatesQuery.data.value ?? []);
const detail = computed<AttrTemplateDetail | undefined>(() => detailQuery.data.value);
const activeVersion = computed<AttrVersionView | undefined>(() => {
  const versions = detail.value?.versions ?? [];
  return versions.find((version) => version.status === "DRAFT")
    ?? versions.find((version) => version.id === detail.value?.currentVersionId);
});
const canEdit = computed(() => auth.can("sys:attr:edit"));
const canPublish = computed(() => auth.can("sys:attr:publish"));
const dictionaries = computed(() => dictionariesQuery.data.value ?? []);

watch(
  templates,
  (items: AttrTemplateSummary[]) => {
    if (!selectedId.value && items[0]?.id) selectedId.value = items[0].id;
  },
  { immediate: true },
);

function selectTemplate(id: string): void {
  selectedId.value = id;
}

function newTemplate(): void {
  selectedId.value = "";
}

async function refreshSelected(): Promise<void> {
  await Promise.all([
    queryClient.invalidateQueries({ queryKey: ["attr", "templates"] }),
    queryClient.invalidateQueries({ queryKey: ["attr", "template", selectedId.value] }),
  ]);
  if (selectedId.value) await detailQuery.refetch();
}

async function saveTemplate(value: SaveEvent): Promise<void> {
  pending.value = true;
  try {
    if (!detail.value?.id) {
      const created = await createAttrTemplate({ ...value.metadata, definition: value.definition });
      if (!created.id) throw new Error("服务器未返回模板编号。");
      selectedId.value = created.id;
      ElMessage.success("首个草稿已保存。");
    } else {
      const version = activeVersion.value;
      if (!version?.id || version.status !== "DRAFT") throw new Error("当前版本不是可编辑草稿。");
      await updateAttrDraft(version.id, {
        definition: value.definition,
        changeNote: "编辑模板草稿",
        version: version.version ?? 0,
      });
      ElMessage.success("草稿已保存。");
    }
    await refreshSelected();
  } catch (error) {
    ElMessage.error(errorMessage(error));
  } finally {
    pending.value = false;
  }
}

async function createDraft(): Promise<void> {
  const id = detail.value?.id;
  if (!id) return;
  pending.value = true;
  try {
    await createAttrDraft(id, "创建后续草稿");
    await refreshSelected();
    ElMessage.success("已创建后续草稿。");
  } catch (error) {
    ElMessage.error(errorMessage(error));
  } finally {
    pending.value = false;
  }
}

async function publishDraft(): Promise<void> {
  const version = activeVersion.value;
  if (!version?.id || version.status !== "DRAFT") return;
  pending.value = true;
  try {
    await publishAttrVersion(version.id, version.version ?? 0);
    await refreshSelected();
    ElMessage.success("模板版本已发布。");
  } catch (error) {
    ElMessage.error(errorMessage(error));
  } finally {
    pending.value = false;
  }
}
</script>

<template>
  <section class="template-workspace">
    <aside class="template-list panel">
      <div class="list-heading">
        <div>
          <p class="eyebrow">
            ATTR · CATALOG
          </p>
          <h1>属性模板</h1>
        </div>
        <button
          v-if="canEdit"
          type="button"
          class="new-button"
          @click="newTemplate"
        >
          新建
        </button>
      </div>
      <p
        v-if="templatesQuery.isError.value"
        class="error-note"
      >
        模板列表读取失败，请刷新后重试。
      </p>
      <p
        v-else-if="!templatesQuery.isLoading.value && templates.length === 0"
        class="empty-list"
      >
        尚无属性模板。
      </p>
      <button
        v-for="template in templates"
        :key="template.id"
        type="button"
        class="template-row"
        :class="{ selected: template.id === selectedId }"
        @click="template.id && selectTemplate(template.id)"
      >
        <span class="template-name">{{ template.name }}</span>
        <span class="template-meta">{{ template.targetKind }} · {{ template.code }}</span>
        <span class="template-meta">{{ template.currentVersionNo ? `版本 ${template.currentVersionNo}` : "尚未发布" }}</span>
      </button>
    </aside>

    <main class="template-editor-area">
      <p
        v-if="detailQuery.isError.value"
        class="error-note panel"
      >
        模板详情读取失败，请重新选择模板。
      </p>
      <div
        v-else-if="detailQuery.isLoading.value && selectedId"
        class="loading-state panel"
      >
        正在读取模板…
      </div>
      <AttrTemplateEditor
        v-else
        :detail="detail"
        :version="activeVersion"
        :dictionaries="dictionaries"
        :can-edit="canEdit"
        :can-publish="canPublish"
        :saving="pending"
        @save="saveTemplate"
        @publish="publishDraft"
        @create-draft="createDraft"
      />
    </main>
  </section>
</template>

<style scoped>
.template-workspace {
  display: grid;
  grid-template-columns: 270px minmax(0, 1fr);
  align-items: start;
  gap: 18px;
}

.template-list {
  overflow: hidden;
}

.list-heading {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 14px;
  border-bottom: 1px solid var(--c-line);
  background: var(--c-surface-2);
}

.eyebrow {
  margin: 0 0 5px;
  color: var(--c-text-2);
  font-family: var(--font-mono);
  font-size: 10px;
}

.list-heading h1 {
  margin: 0;
  font-size: 16px;
}

.new-button {
  min-height: 32px;
  padding: 0 9px;
  border: 1px solid var(--c-line-strong);
  border-radius: 2px;
  background: var(--c-surface);
  color: var(--c-text);
  cursor: pointer;
}

.template-row {
  display: grid;
  width: 100%;
  gap: 4px;
  padding: 11px 14px;
  border: 0;
  border-bottom: 1px solid var(--c-line);
  background: var(--c-surface);
  text-align: left;
  cursor: pointer;
}

.template-row:hover {
  background: var(--c-surface-2);
}

.template-row.selected {
  background: var(--c-ink-bg);
  box-shadow: inset 3px 0 var(--c-ink);
}

.template-name {
  font-weight: 600;
}

.template-meta,
.empty-list,
.loading-state,
.error-note {
  color: var(--c-text-2);
  font-size: 12px;
}

.empty-list,
.loading-state,
.error-note {
  padding: 14px;
}

.error-note {
  color: var(--c-alarm);
}

.template-editor-area {
  min-width: 0;
}

@media (max-width: 940px) {
  .template-workspace {
    grid-template-columns: 1fr;
  }

  .template-list {
    max-height: 240px;
    overflow-y: auto;
  }
}
</style>
