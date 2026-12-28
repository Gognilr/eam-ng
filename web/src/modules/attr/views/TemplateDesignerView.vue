<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { onlineManager, useQuery, useQueryClient } from "@tanstack/vue-query";
import { useRoute } from "vue-router";
import TemplateMigration from "../components/TemplateMigration.vue";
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
const route = useRoute();
const selectedClass = computed(() => typeof route.query.category === "string" &&
  auth.can("asset:class:view") ? route.query.category : undefined);
const queryClient = useQueryClient();
const selectedId = ref("");
const creating = ref(false);
const online = ref(onlineManager.isOnline() && navigator.onLine);
const stopOnline = onlineManager.subscribe((value) => { online.value = value; });
onBeforeUnmount(stopOnline);

const pending = ref(false);
const templatesQuery = useQuery({ queryKey: ["attr", "templates"], queryFn: listAttrTemplates });
const detailQuery = useQuery({
  queryKey: computed(() => ["attr", "template", selectedId.value] as const),
  queryFn: async ({ queryKey: [, , id], signal }) => {
    const result = await getAttrTemplate(id, signal);
    if (result.id !== id) throw new Error("模板编号与请求不一致，请重新读取。");
    return result;
  },
  enabled: computed(() => selectedId.value.length > 0),
});
const dictionariesQuery = useQuery({ queryKey: ["config", "dictionaries"], queryFn: listDictionaries });
const templates = computed(() => templatesQuery.data.value ?? []);
const detail = computed<AttrTemplateDetail | undefined>(() => {
  const value = detailQuery.data.value;
  return selectedId.value && value?.id === selectedId.value ? value : undefined;
});
const detailReady = computed(() => online.value && !detailQuery.isFetching.value
  && !detailQuery.isPaused.value && detailQuery.isSuccess.value && !!detail.value);
const allowWrite = computed(() => online.value && (creating.value || detailReady.value));
const activeVersion = computed<AttrVersionView | undefined>(() => {
  const versions = detail.value?.versions?.filter((version) => version.templateId === detail.value?.id) ?? [];
  return versions.find((version) => version.status === "DRAFT")
    ?? versions.find((version) => version.id === detail.value?.currentVersionId);
});
const canEdit = computed(() => auth.can("sys:attr:edit"));
const canPublish = computed(() => auth.can("sys:attr:publish"));
const dictionaries = computed(() => dictionariesQuery.data.value ?? []);

watch(
  templates,
  (items: AttrTemplateSummary[]) => {
    if (!templatesQuery.isSuccess.value || creating.value || selectedId.value) return;
    if (route.query.template) {
      const linked = items.find(item => item.id && item.id === route.query.template
        && (!selectedClass.value || (item.targetKind === "EQUIP_CLASS" && item.targetRef === selectedClass.value)));
      if (linked?.id) selectedId.value = linked.id;
      return;
    }
    if (selectedClass.value) {
      const bound = items.find(t => t.targetKind === "EQUIP_CLASS" && t.targetRef === selectedClass.value);
      if (bound?.id) selectedId.value = bound.id;
      else if (canEdit.value) newTemplate();
      return;
    }
    if (items[0]?.id) selectedId.value = items[0].id;
  },
  { immediate: true },
);

function selectTemplate(id: string): void {
  if (pending.value) return;
  creating.value = false;
  selectedId.value = id;
}

function newTemplate(): void {
  if (pending.value || !canEdit.value) return;
  creating.value = true;
  selectedId.value = "";
}

async function refreshSelected(): Promise<void> {
  await Promise.all([
    queryClient.invalidateQueries({ queryKey: ["attr", "templates"] }),
    queryClient.invalidateQueries({ queryKey: ["attr", "template", selectedId.value] }),
  ]);
}

async function saveTemplate(value: SaveEvent): Promise<void> {
  if (pending.value || !allowWrite.value || !canEdit.value) return;
  const version = activeVersion.value;
  if (!creating.value && (!version?.id || version.status !== "DRAFT" || version.version === undefined)) return;
  pending.value = true;
  try {
    if (creating.value) {
      const created = await createAttrTemplate({ ...value.metadata, definition: value.definition });
      if (!created.id) throw new Error("服务器未返回模板编号。");
      selectedId.value = created.id;
      creating.value = false;
      ElMessage.success("首个草稿已保存。");
    } else if (version?.id && version.version !== undefined) {
      await updateAttrDraft(version.id, {
        definition: value.definition,
        changeNote: "编辑模板草稿",
        version: version.version,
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
  if (!id || pending.value || !detailReady.value || !canEdit.value) return;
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
  if (!version?.id || version.status !== "DRAFT" || version.version === undefined
    || pending.value || !detailReady.value || !canPublish.value) return;
  pending.value = true;
  try {
    await publishAttrVersion(version.id, version.version);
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
          :disabled="pending"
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
        :disabled="pending"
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
        v-if="!online || detailQuery.isPaused.value"
        class="loading-state panel"
        role="status"
      >
        网络已断开，暂不能保存或发布模板。
      </p>
      <p
        v-else-if="selectedId && detailQuery.isFetching.value"
        class="loading-state panel"
        role="status"
      >
        正在读取模板…
      </p>
      <div
        v-else-if="selectedId && detailQuery.isError.value"
        class="error-note panel"
        role="alert"
      >
        模板详情读取失败：{{ errorMessage(detailQuery.error.value) }}
        <button
          type="button"
          @click="detailQuery.refetch()"
        >
          重新读取
        </button>
      </div>
      <AttrTemplateEditor
        v-if="creating || detail"
        :key="creating ? 'create' : selectedId"
        :detail="detail"
        :selected-class="selectedClass"
        :version="activeVersion"
        :dictionaries="dictionaries"
        :can-edit="canEdit && allowWrite"
        :can-publish="canPublish && detailReady"
        :saving="pending"
        @save="saveTemplate"
        @publish="publishDraft"
        @create-draft="createDraft"
      />
      <p
        v-else-if="!selectedId && online"
        class="empty-list panel"
      >
        请选择已有模板，或点击「新建」。
      </p>
      <TemplateMigration
        v-if="detailReady && detail?.targetKind === 'EQUIP_CLASS' && detail.currentVersionId && canPublish"
        :key="detail.id + '/' + detail.version"
        :detail="detail"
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
