<script setup lang="ts">
import { computed, ref, watch } from "vue";
import type { components } from "@/api/generated/schema";
import type { PrintVersion } from "@/api/print";
type Section = { title: string; fields: Array<{ path: string; label: string }> };
const props = defineProps<{ version: PrintVersion; busy?: boolean }>();
const emit = defineEmits<{
  save: [body: components["schemas"]["PrintVersionSaveRequest"]];
  publish: [];
  preview: [];
}>();
const html = ref("");
const css = ref("");
const sample = ref("{}");
const sections = ref<Section[]>([]);
const error = ref("");
const editable = computed(() => props.version.availableActions?.includes("save") ?? false);
const publishOffered = computed(() => props.version.availableActions?.includes("publish") ?? false);
function draftSnapshot() {
  return { html: html.value, css: css.value, sample: sample.value, layout: JSON.stringify(sections.value) };
}
const savedDraft = ref(draftSnapshot());
const hasUnsavedChanges = computed(() => {
  const draft = draftSnapshot();
  const saved = savedDraft.value;
  return draft.html !== saved.html || draft.css !== saved.css || draft.sample !== saved.sample || draft.layout !== saved.layout;
});
watch(
  () => props.version,
  (v) => {
    html.value = v.html ?? "";
    css.value = v.css ?? "";
    sample.value = JSON.stringify(v.sampleModel ?? {}, null, 2);
    const layout = v.layout as unknown as { sections?: Section[] };
    sections.value = (layout?.sections ?? []).map((section) => ({
      title: section.title,
      fields: section.fields.map((field) => ({ ...field })),
    }));
    // Q-190：只有服务器回传草稿才能更新对照底稿；发出保存请求不等于保存成功。
    savedDraft.value = draftSnapshot();
    error.value = "";
  },
  { immediate: true },
);
function save(): void {
  try {
    const sampleModel: unknown = JSON.parse(sample.value);
    if (!sampleModel || typeof sampleModel !== "object" || Array.isArray(sampleModel))
      throw new Error("模型必须为对象");
    emit("save", {
      version: props.version.version ?? 0,
      html: html.value,
      css: css.value,
      layout: { sections: sections.value },
      sampleModel: sampleModel as Record<string, unknown>,
    });
  } catch {
    error.value = "示例模型 JSON 格式无效";
  }
}
function publish(): void {
  if (publishOffered.value && !props.busy && !hasUnsavedChanges.value) emit("publish");
}
function move(index: number, offset: number): void {
  const target = index + offset;
  if (target < 0 || target >= sections.value.length) return;
  const section = sections.value.splice(index, 1)[0];
  if (section) sections.value.splice(target, 0, section);
}
</script>
<template>
  <div class="version-editor">
    <div class="tool-toolbar">
      <span class="font-mono">版本 {{ version.versionNo }} · {{ version.status }}</span><button
        v-if="editable"
        type="button"
        data-action="save"
        :disabled="busy"
        @click="save"
      >
        保存
      </button><button
        v-if="publishOffered"
        type="button"
        data-action="publish"
        :disabled="busy || hasUnsavedChanges"
        @click="publish"
      >
        发布
      </button><button
        type="button"
        :disabled="busy"
        @click="emit('preview')"
      >
        预览已保存版本
      </button>
    </div>
    <p
      v-if="publishOffered && hasUnsavedChanges"
      role="status"
    >
      请先保存修改，再发布。
    </p>
    <p
      v-if="error"
      role="alert"
      class="tool-error"
    >
      {{ error }}
    </p>
    <fieldset :disabled="!editable || busy">
      <legend>字段布局</legend>
      <div
        v-for="(section, index) in sections"
        :key="index"
        class="layout-section"
      >
        <div class="tool-toolbar">
          <input
            v-model="section.title"
            aria-label="分区标题"
          ><button
            type="button"
            :disabled="index === 0"
            @click="move(index, -1)"
          >
            上移
          </button><button
            type="button"
            :disabled="index === sections.length - 1"
            @click="move(index, 1)"
          >
            下移
          </button><button
            type="button"
            @click="sections.splice(index, 1)"
          >
            移除分区
          </button>
        </div>
        <div
          v-for="(field, fieldIndex) in section.fields"
          :key="fieldIndex"
          class="tool-toolbar"
        >
          <input
            v-model="field.path"
            aria-label="字段路径"
          ><input
            v-model="field.label"
            aria-label="字段标签"
          ><button
            type="button"
            @click="section.fields.splice(fieldIndex, 1)"
          >
            移除字段
          </button>
        </div>
        <button
          type="button"
          @click="section.fields.push({ path: '', label: '' })"
        >
          添加字段
        </button>
      </div>
      <button
        type="button"
        @click="sections.push({ title: '', fields: [] })"
      >
        添加分区
      </button>
    </fieldset>
    <label>模板 HTML<textarea
      v-model="html"
      aria-label="模板 HTML"
      rows="8"
      :disabled="!editable || busy"
      spellcheck="false"
    /></label><label>模板 CSS<textarea
      v-model="css"
      aria-label="模板 CSS"
      rows="4"
      :disabled="!editable || busy"
      spellcheck="false"
    /></label><label>示例模型<textarea
      v-model="sample"
      aria-label="示例模型"
      rows="6"
      :disabled="!editable || busy"
      spellcheck="false"
    />
    </label>
  </div>
</template>
<style scoped>
.version-editor {
  display: grid;
  gap: 14px;
}
label {
  display: grid;
  gap: 6px;
}
textarea,
input {
  font-family: var(--font-mono);
  font-size: 13px;
  background: var(--c-surface);
  color: var(--c-text);
  border: 1px solid var(--c-line-strong);
  border-radius: 3px;
  padding: 8px;
  min-width: 0;
}
textarea {
  width: 100%;
  box-sizing: border-box;
  resize: vertical;
}
fieldset {
  border: 1px solid var(--c-line);
  min-width: 0;
}
.layout-section {
  padding: 10px 0;
  border-bottom: 1px solid var(--c-line);
}
button {
  font: inherit;
  padding: 7px 12px;
  background: var(--c-surface);
  border: 1px solid var(--c-line-strong);
  border-radius: 3px;
  cursor: pointer;
}
button:disabled {
  opacity: 0.5;
  cursor: default;
}
</style>
