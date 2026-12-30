<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from "vue";
import { client, unwrap } from "@/api/client";
import type { components } from "@/api/generated/schema";
import { errorMessage } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";
import { parseAttributeDefinition } from "../types";
type S = components["schemas"];
const props = defineProps<{ detail: S["AttrTemplateDetail"] }>();
const auth = useAuthStore();
const versions = computed(() => props.detail.versions?.filter(v => v.templateId === props.detail.id) ?? []);
const prior = computed(() => versions.value.filter(v => v.status === "RETIRED"));
const version = ref("");
const from = ref("");
const to = ref("");
const input = computed(() => parseAttributeDefinition(versions.value.find(v => v.id === version.value)?.definition).fields);
const output = computed(() => parseAttributeDefinition(versions.value.find(v => v.id === props.detail.currentVersionId)?.definition)
  .fields.filter(f => f.type === input.value.find(i => i.code === from.value)?.type && f.code !== from.value));
const preview = shallowRef<S["AttrMigrationPreview"]>();
const status = shallowRef<S["AttrMigrationStatus"]>();
const busy = ref(false);
const started = ref(false);
const error = ref("");
const abort = new AbortController();
onBeforeUnmount(() => abort.abort());
watch(() => auth.user, () => { abort.abort(); preview.value = status.value = undefined; }, { deep: true });
watch(version, () => { from.value = ""; });
watch(from, () => { to.value = ""; });
watch([from, to, version], () => { preview.value = status.value = undefined; started.value = false; });
async function submit(action: "preview" | "run" | "refresh") {
  const { id: templateId, currentVersionId: toVersionId } = props.detail;
  const signal = abort.signal;
  if (busy.value || signal.aborted || !templateId || !toVersionId || !auth.can("sys:attr:publish")) return;
  busy.value = true;
  error.value = "";
  try {
    if (action === "preview") {
      preview.value = status.value = undefined;
      const result = await client.POST("/api/v1/attr/migrations", { signal, body: {
        templateId, fromVersionId: version.value, toVersionId,
        mapping: { operations: [{ type: "RENAME_FIELD", from: from.value, to: to.value }] },
      } }).then(unwrap);
      if (result.templateId !== templateId || result.fromVersionId !== version.value || result.toVersionId !== toVersionId)
        throw new Error("迁移来源与当前选择不一致");
      if (!signal.aborted) preview.value = result;
      return;
    }
    const id = preview.value?.id;
    if (!id) return;
    const params = { path: { id } };
    if (action === "run") {
      if (started.value || !window.confirm("将按预览的原版和字段执行迁移，是否继续？")) return;
      started.value = true;
      await client.POST("/api/v1/attr/migrations/{id}/actions/run", { params, signal }).then(unwrap);
    }
    const result = await client.GET("/api/v1/attr/migrations/{id}", { params, signal, cache: "no-store" }).then(unwrap);
    if (!signal.aborted && result.id === id) status.value = result;
  } catch (e) {
    if (!signal.aborted) error.value = errorMessage(e) + (started.value ? " 请先刷新任务状态。" : "");
  } finally { busy.value = false; }
}
</script>
<template>
  <details
    v-if="prior.length"
    class="migration"
  >
    <summary>历史参数迁移 · 同类型顶层字段改名</summary>
    <fieldset :disabled="busy || started">
      <label>原版本<select v-model="version"><option
        v-for="v in prior"
        :key="v.id"
        :value="v.id"
      >{{ v.versionNo }}</option></select></label>
      <label>原字段<select v-model="from"><option
        v-for="f in input"
        :key="f.code"
        :value="f.code"
      >{{ f.name }} ({{ f.code }})</option></select></label>
      <label>发布版字段<select v-model="to"><option
        v-for="f in output"
        :key="f.code"
        :value="f.code"
      >{{ f.name }} ({{ f.code }})</option></select></label>
      <button
        type="button"
        :disabled="!to"
        @click="submit('preview')"
      >
        预览影响
      </button>
    </fieldset>
    <template v-if="preview?.id">
      <p>涉及 {{ preview.affectedCount }} 条 · 已处理 {{ status?.doneCount ?? preview.doneCount }} 条 · {{ status?.status ?? preview.status }}</p>
      <p>{{ status?.errorSummary ?? preview.errorSummary }}</p>
      <button
        v-if="!started && !preview.errorSummary"
        type="button"
        :disabled="busy"
        @click="submit('run')"
      >
        确认执行迁移
      </button>
      <button
        type="button"
        :disabled="busy"
        @click="submit('refresh')"
      >
        刷新任务
      </button>
    </template>
    <p
      v-if="error"
      role="alert"
    >
      {{ error }}
    </p>
  </details>
</template>
<style scoped>
.migration { padding: 16px; }
fieldset { display: flex; gap: 12px; flex-wrap: wrap; border: 0; }
select { margin-left: 6px; padding: 6px; }
</style>
