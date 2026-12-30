<script setup lang="ts">
import { computed, reactive, ref, watch } from "vue";
import type { components } from "@/api/generated/schema";
import DynamicAttributeForm from "./DynamicAttributeForm.vue";
import {
  attributeFieldTypes,
  emptyAttributeDefinition,
  parseAttributeDefinition,
  type AttributeDefinition,
  type AttributeField,
} from "../types";

type TemplateDetail = components["schemas"]["AttrTemplateDetail"];
type TemplateVersion = components["schemas"]["AttrVersionView"];
type DictionaryType = components["schemas"]["DictionaryTypeView"];

const props = withDefaults(
  defineProps<{
    detail?: TemplateDetail;
    selectedClass?: string;
    version?: TemplateVersion;
    dictionaries?: DictionaryType[];
    canEdit: boolean;
    canPublish: boolean;
    saving?: boolean;
  }>(),
  { detail: undefined, selectedClass: undefined, version: undefined, dictionaries: () => [], saving: false },
);
const emit = defineEmits<{
  save: [value: { metadata: TemplateMetadata; definition: AttributeDefinition }];
  publish: [];
  createDraft: [];
}>();

interface TemplateMetadata {
  code: string;
  name: string;
  targetKind: string;
  targetRef?: string;
  description?: string;
}

const targetKinds = ["EQUIP_CLASS", "SE_REG", "DOC_EXT", "METER_CLASS", "TICKET_TYPE", "RECORD_TYPE"];
const metadata = reactive({ code: "", name: "", targetKind: "EQUIP_CLASS", targetRef: "", description: "" });
const definition = ref<AttributeDefinition>(emptyAttributeDefinition());
const previewValues = ref<Record<string, unknown>>({});
const previewVisible = ref(false);
const localCodeEdits = ref(new Set<string>());
const saving = computed(() => props.saving);
const isNew = computed(() => !props.detail?.id);
const activeDraft = computed(() => props.version?.status === "DRAFT");
const editable = computed(() => props.canEdit && (isNew.value || activeDraft.value));
const canCreateDraft = computed(
  () => props.canEdit && Boolean(props.detail?.currentVersionId) && !props.detail?.versions?.some((item) => item.status === "DRAFT"),
);

function publishedFieldCodes(): Set<string> {
  const published = props.detail?.versions?.find((item) => item.id === props.detail?.currentVersionId);
  if (!published?.definition) return new Set();
  const current = parseAttributeDefinition(published.definition);
  return new Set(current.fields.map((field) => field.code));
}

const existingPublishedCodes = computed(() => publishedFieldCodes());

function resetEditor(): void {
  metadata.code = props.detail?.code ?? "";
  metadata.name = props.detail?.name ?? "";
  metadata.targetKind = props.detail?.targetKind ?? "EQUIP_CLASS";
  metadata.targetRef = props.detail?.targetRef ?? (isNew.value ? props.selectedClass ?? "" : "");
  metadata.description = props.detail?.description ?? "";
  definition.value = props.version?.definition
    ? parseAttributeDefinition(props.version.definition)
    : emptyAttributeDefinition();
  previewValues.value = {};
  localCodeEdits.value = new Set();
}

watch(() => [props.detail, props.version], resetEditor, { immediate: true });

function pipelineFields() {
  if (!editable.value || definition.value.fields.length) return;
  const fields: [string, string, AttributeField["type"]][] = [
    ["startPoint", "起点", "TEXT"], ["endPoint", "终点", "TEXT"], ["medium", "介质", "TEXT"],
    ["nominalDiameter", "公称直径", "NUMBER"], ["pipeGrade", "管道级别", "TEXT"],
    ["designPressure", "设计压力", "NUMBER"], ["designTemperature", "设计温度", "NUMBER"],
    ["operatingPressure", "操作压力", "NUMBER"], ["operatingTemperature", "操作温度", "NUMBER"],
    ["material", "材质", "TEXT"], ["insulation", "保温类型", "TEXT"],
    ["length", "长度", "NUMBER"], ["corrosionFocus", "是否腐蚀监测重点", "BOOLEAN"],
  ];
  definition.value.fields = fields.map(([code, name, type]) => ({ code, name, type, importable: true }));
  localCodeEdits.value = new Set(fields.map(([code]) => code));
}

function addField(): void {
  const nextCode = `field${definition.value.fields.length + 1}`;
  definition.value.fields.push({
    code: nextCode,
    name: "新字段",
    type: "TEXT",
    required: false,
  });
  localCodeEdits.value.add(nextCode);
}

function updateCode(field: AttributeField, value: string): void {
  localCodeEdits.value.delete(field.code);
  field.code = value;
  localCodeEdits.value.add(value);
}

function removeField(index: number): void {
  const field = definition.value.fields[index];
  if (!field || existingPublishedCodes.value.has(field.code)) return;
  localCodeEdits.value.delete(field.code);
  definition.value.fields.splice(index, 1);
}

function canEditCode(field: AttributeField): boolean {
  return isNew.value || localCodeEdits.value.has(field.code);
}

function canRemoveField(field: AttributeField): boolean {
  return editable.value && !existingPublishedCodes.value.has(field.code);
}

function cloneDefinition(): AttributeDefinition {
  return JSON.parse(JSON.stringify(definition.value)) as AttributeDefinition;
}

function save(): void {
  const value: TemplateMetadata = {
    code: metadata.code.trim(),
    name: metadata.name.trim(),
    targetKind: metadata.targetKind,
    targetRef: metadata.targetRef.trim() || undefined,
    description: metadata.description.trim() || undefined,
  };
  emit("save", { metadata: value, definition: cloneDefinition() });
}

function optionsText(field: AttributeField): string {
  return (field.options ?? []).map((option) => `${option.code}=${option.name}`).join("\n");
}

function updateOptions(field: AttributeField, value: string): void {
  field.options = value
    .split("\n")
    .map((line) => line.trim())
    .filter(Boolean)
    .map((line) => {
      const separator = line.indexOf("=");
      const code = separator < 0 ? line : line.slice(0, separator).trim();
      const name = separator < 0 ? line : line.slice(separator + 1).trim();
      return { code, name };
    });
}
</script>

<template>
  <section class="editor">
    <header class="editor-heading">
      <div>
        <p class="eyebrow">
          ATTR · TEMPLATE
        </p>
        <h1 class="page-heading">
          {{ isNew ? "新建属性模板" : detail?.name }}
        </h1>
        <p class="page-note">
          <span v-if="version">版本 {{ version.versionNo }} · {{ version.status === "DRAFT" ? "草稿" : "只读版本" }}</span>
          <span v-else>先定义字段，再保存为首个草稿版本。</span>
        </p>
      </div>
      <div class="heading-actions">
        <button
          v-if="canCreateDraft"
          type="button"
          class="button secondary"
          :disabled="saving"
          @click="emit('createDraft')"
        >
          创建后续草稿
        </button>
        <button
          v-if="activeDraft && canPublish"
          type="button"
          class="button secondary"
          :disabled="saving"
          @click="emit('publish')"
        >
          发布版本
        </button>
        <button
          v-if="editable"
          type="button"
          class="button primary"
          :disabled="saving"
          @click="save"
        >
          {{ saving ? "保存中…" : "保存草稿" }}
        </button>
      </div>
    </header>

    <div class="metadata-grid">
      <label>
        <span>模板编码</span>
        <input
          v-model="metadata.code"
          :disabled="!isNew || !canEdit"
          maxlength="64"
          required
        >
      </label>
      <label>
        <span>模板名称</span>
        <input
          v-model="metadata.name"
          :disabled="!isNew || !canEdit"
          maxlength="100"
          required
        >
      </label>
      <label>
        <span>目标类型</span>
        <select
          v-model="metadata.targetKind"
          :disabled="!isNew || !canEdit"
        >
          <option
            v-for="kind in targetKinds"
            :key="kind"
            :value="kind"
          >{{ kind }}</option>
        </select>
      </label>
      <label>
        <span>{{ isNew && metadata.targetKind === "EQUIP_CLASS" ? "绑定子类 UUID（可选）" : "绑定对象编号/编码" }}</span>
        <input
          v-model="metadata.targetRef"
          :disabled="!isNew || !canEdit"
          maxlength="64"
        >
        <small v-if="isNew && metadata.targetKind === 'EQUIP_CLASS'">
          精确绑定填写真实设备子类的 UUID；留空创建通用模板。
        </small>
      </label>
      <label class="description-field">
        <span>说明</span>
        <input
          v-model="metadata.description"
          :disabled="!isNew || !canEdit"
          maxlength="300"
        >
      </label>
    </div>

    <section class="definition-section">
      <div class="section-heading">
        <div>
          <h2>字段定义</h2>
          <p class="page-note">
            编码用于数据存储和查询，已发布字段的编码通过迁移向导变更。T10 字段需核对管道技术资料，配置数值单位和必填项后再发布。
          </p>
        </div>
        <button
          v-if="metadata.targetKind === 'EQUIP_CLASS' && !definition.fields.length"
          type="button"
          class="button secondary"
          :disabled="!editable"
          @click="pipelineFields"
        >
          加入 T10 管道字段
        </button>
        <button
          type="button"
          class="button secondary"
          :disabled="!editable"
          @click="addField"
        >
          新增字段
        </button>
      </div>
      <div
        v-if="definition.fields.length === 0"
        class="empty-state"
      >
        尚无字段。新增字段后可在下方预览动态表单。
      </div>
      <div
        v-else
        class="field-table-wrap"
      >
        <table class="field-table">
          <thead>
            <tr>
              <th>编码</th>
              <th>名称</th>
              <th>类型</th>
              <th>必填</th>
              <th>导入和台账</th>
              <th>单位 / 精度</th>
              <th>范围</th>
              <th>选项</th>
              <th>操作</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="(field, index) in definition.fields"
              :key="field.code"
            >
              <td>
                <input
                  :value="field.code"
                  :readonly="!canEditCode(field)"
                  :disabled="!editable"
                  aria-label="字段编码"
                  @input="updateCode(field, ($event.target as HTMLInputElement).value)"
                >
              </td>
              <td>
                <input
                  v-model="field.name"
                  :disabled="!editable"
                  aria-label="字段名称"
                  required
                >
              </td>
              <td>
                <select
                  v-model="field.type"
                  :disabled="!editable"
                  aria-label="字段类型"
                >
                  <option
                    v-for="type in attributeFieldTypes"
                    :key="type"
                    :value="type"
                  >
                    {{ type }}
                  </option>
                </select>
              </td>
              <td class="center-cell">
                <input
                  v-model="field.required"
                  type="checkbox"
                  :disabled="!editable"
                  aria-label="必填"
                >
              </td>
              <td>
                <label><input
                  v-model="field.importable"
                  type="checkbox"
                  :disabled="!editable || field.type === 'FILE'"
                >导入</label>
                <label><input
                  v-model="field.searchable"
                  type="checkbox"
                  :disabled="!editable"
                >筛选</label>
                <label><input
                  v-model="field.listable"
                  type="checkbox"
                  :disabled="!editable"
                >列表</label>
              </td>
              <td>
                <div class="compact-pair">
                  <input
                    v-if="field.type === 'NUMBER' || field.type === 'INTEGER'"
                    v-model="field.unit"
                    :disabled="!editable"
                    placeholder="单位编码"
                    aria-label="单位编码"
                  >
                  <input
                    v-if="field.type === 'NUMBER' || field.type === 'INTEGER'"
                    v-model.number="field.precision"
                    :disabled="!editable"
                    type="number"
                    min="0"
                    aria-label="精度"
                  >
                  <span v-if="field.type !== 'NUMBER' && field.type !== 'INTEGER'">—</span>
                </div>
              </td>
              <td>
                <div class="compact-pair">
                  <input
                    v-if="field.type === 'NUMBER' || field.type === 'INTEGER'"
                    v-model.number="field.min"
                    :disabled="!editable"
                    type="number"
                    placeholder="最小"
                    aria-label="最小值"
                  >
                  <input
                    v-if="field.type === 'NUMBER' || field.type === 'INTEGER'"
                    v-model.number="field.max"
                    :disabled="!editable"
                    type="number"
                    placeholder="最大"
                    aria-label="最大值"
                  >
                  <span v-if="field.type !== 'NUMBER' && field.type !== 'INTEGER'">—</span>
                </div>
              </td>
              <td>
                <div
                  v-if="field.type === 'ENUM'"
                  class="choice-editor"
                >
                  <textarea
                    :value="optionsText(field)"
                    :disabled="!editable"
                    aria-label="枚举选项"
                    placeholder="编码=名称，每行一项"
                    rows="2"
                    @input="updateOptions(field, ($event.target as HTMLTextAreaElement).value)"
                  />
                  <label class="multiple-label">
                    <input
                      v-model="field.multiple"
                      type="checkbox"
                      :disabled="!editable"
                    >多选
                  </label>
                </div>
                <div
                  v-else-if="field.type === 'DICT'"
                  class="choice-editor"
                >
                  <input
                    v-model="field.dictType"
                    :disabled="!editable"
                    aria-label="字典类型编码"
                    placeholder="字典类型编码"
                  >
                  <label class="multiple-label">
                    <input
                      v-model="field.multiple"
                      type="checkbox"
                      :disabled="!editable"
                    >多选
                  </label>
                </div>
                <span v-else>—</span>
              </td>
              <td>
                <button
                  type="button"
                  class="text-button"
                  :disabled="!canRemoveField(field)"
                  :title="existingPublishedCodes.has(field.code) ? '已发布字段不能直接删除，请使用迁移向导' : '删除草稿字段'"
                  @click="removeField(index)"
                >
                  删除
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>

    <section class="preview-section">
      <div class="section-heading">
        <div>
          <h2>动态表单预览</h2>
          <p class="page-note">
            预览值仅保留在当前页面，用于检查字段类型、必填和枚举选项。
          </p>
        </div>
        <button
          type="button"
          class="button secondary"
          @click="previewVisible = !previewVisible"
        >
          {{ previewVisible ? "收起预览" : "打开预览" }}
        </button>
      </div>
      <DynamicAttributeForm
        v-if="previewVisible"
        v-model="previewValues"
        :definition="definition"
        :dictionaries="dictionaries"
      />
    </section>
  </section>
</template>

<style scoped>
.editor {
  display: grid;
  gap: 18px;
}

.editor-heading,
.section-heading {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
}

.eyebrow {
  margin: 0 0 7px;
  color: var(--c-text-2);
  font-family: var(--font-mono);
  font-size: 11px;
}

.heading-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 8px;
}

.metadata-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12px;
  padding: 16px;
  border: 1px solid var(--c-line);
  background: var(--c-surface);
}

.metadata-grid label,
.definition-help {
  display: grid;
  gap: 5px;
  color: var(--c-text-2);
  font-size: 12px;
}

.metadata-grid input,
.metadata-grid select,
.field-table input:not([type="checkbox"]),
.field-table select,
.field-table textarea {
  width: 100%;
  min-width: 64px;
  min-height: 34px;
  padding: 6px 8px;
  border: 1px solid var(--c-line-strong);
  border-radius: 2px;
  background: var(--c-surface);
  color: var(--c-text);
}

.metadata-grid input:disabled,
.metadata-grid select:disabled,
.field-table input:disabled,
.field-table select:disabled,
.field-table textarea:disabled {
  color: var(--c-text-2);
  background: var(--c-surface-2);
}

.description-field {
  grid-column: span 3;
}

.definition-section,
.preview-section {
  padding: 16px;
  border: 1px solid var(--c-line);
  background: var(--c-surface);
}

.section-heading h2 {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
}

.section-heading .page-note {
  font-size: 12px;
}

.button {
  min-height: 34px;
  padding: 0 12px;
  border: 1px solid var(--c-line-strong);
  border-radius: 2px;
  background: var(--c-surface);
  color: var(--c-text);
  cursor: pointer;
}

.button.primary {
  border-color: var(--c-ink);
  background: var(--c-ink);
  color: #fff;
}

.button:disabled,
.text-button:disabled {
  cursor: not-allowed;
  opacity: 0.55;
}

.empty-state {
  margin-top: 14px;
  padding: 18px;
  border: 1px dashed var(--c-line-strong);
  color: var(--c-text-2);
}

.field-table-wrap {
  margin-top: 14px;
  overflow-x: auto;
}

.field-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12px;
}

.field-table th,
.field-table td {
  padding: 7px;
  border: 1px solid var(--c-line);
  text-align: left;
  vertical-align: middle;
}

.field-table th {
  background: var(--c-surface-2);
  color: var(--c-text-2);
  font-weight: 600;
}

.field-table input[type="checkbox"] {
  width: 16px;
  height: 16px;
  accent-color: var(--c-ink);
}

.center-cell {
  text-align: center !important;
}

.compact-pair {
  display: flex;
  min-width: 120px;
  gap: 4px;
}

.multiple-label {
  display: flex;
  align-items: center;
  gap: 4px;
  white-space: nowrap;
}

.choice-editor {
  display: grid;
  gap: 5px;
}

.text-button {
  padding: 4px 6px;
  border: 0;
  background: transparent;
  color: var(--c-alarm);
  cursor: pointer;
}

.preview-section :deep(.dynamic-form) {
  margin-top: 14px;
}

@media (max-width: 900px) {
  .metadata-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }

  .description-field {
    grid-column: span 2;
  }
}

@media (max-width: 650px) {
  .editor-heading,
  .section-heading {
    align-items: flex-start;
    flex-direction: column;
  }

  .metadata-grid {
    grid-template-columns: 1fr;
  }

  .description-field {
    grid-column: auto;
  }
}
</style>
