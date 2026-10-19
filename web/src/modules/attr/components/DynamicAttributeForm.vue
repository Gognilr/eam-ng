<script setup lang="ts">
import { computed } from "vue";
import type { components } from "@/api/generated/schema";
import { previewEntries, type AttributeDefinition, type AttributePreviewEntry } from "../types";

type DictionaryType = components["schemas"]["DictionaryTypeView"];

const props = withDefaults(
  defineProps<{
    definition: AttributeDefinition;
    modelValue: Record<string, unknown>;
    dictionaries?: DictionaryType[];
    disabled?: boolean;
  }>(),
  { dictionaries: () => [], disabled: false },
);
const emit = defineEmits<{ "update:modelValue": [value: Record<string, unknown>] }>();

const sections = computed(() => {
  const grouped = new Map<string, AttributePreviewEntry[]>();
  for (const entry of previewEntries(props.definition)) {
    const section = grouped.get(entry.section) ?? [];
    section.push(entry);
    grouped.set(entry.section, section);
  }
  return [...grouped.entries()].map(([name, fields]) => ({ name, fields }));
});

function optionsFor(entry: AttributePreviewEntry): Array<{ code: string; name: string }> {
  if (entry.field.type === "ENUM") return entry.field.options ?? [];
  if (entry.field.type !== "DICT") return [];
  const dictionary = props.dictionaries.find((item) => item.code === entry.field.dictType);
  return (dictionary?.items ?? [])
    .filter((item) => item.enabled !== false)
    .map((item) => ({ code: item.code ?? "", name: item.name ?? item.code ?? "" }));
}

function controlType(type: string): string {
  if (type === "DATE") return "date";
  if (type === "NUMBER" || type === "INTEGER") return "number";
  return "text";
}

function stepFor(field: AttributePreviewEntry["field"]): string {
  if (field.type === "INTEGER") return "1";
  if (field.precision === undefined) return "any";
  return String(10 ** -field.precision);
}

function setValue(path: string, value: unknown): void {
  emit("update:modelValue", { ...props.modelValue, [path]: value });
}

function setInputValue(entry: AttributePreviewEntry, event: Event): void {
  const target = event.target as HTMLInputElement;
  if (entry.field.type === "BOOLEAN") {
    setValue(entry.path, target.checked);
    return;
  }
  if (entry.field.type === "NUMBER" || entry.field.type === "INTEGER") {
    setValue(entry.path, target.value === "" ? undefined : Number(target.value));
    return;
  }
  if (entry.field.type === "FILE") {
    setValue(entry.path, Array.from(target.files ?? []).map((file) => file.name));
    return;
  }
  setValue(entry.path, target.value);
}

function setChoiceValue(entry: AttributePreviewEntry, event: Event): void {
  const target = event.target as HTMLSelectElement;
  setValue(
    entry.path,
    target.multiple
      ? Array.from(target.selectedOptions).map((option) => option.value)
      : target.value,
  );
}
</script>

<template>
  <div class="dynamic-form">
    <p
      v-if="sections.length === 0"
      class="empty-fields"
    >
      当前版本没有属性字段。
    </p>
    <section
      v-for="section in sections"
      :key="section.name"
      class="field-section"
    >
      <h3>{{ section.name }}</h3>
      <div class="field-grid">
        <label
          v-for="entry in section.fields"
          :key="entry.path"
          class="dynamic-field"
        >
          <span class="field-label">
            {{ entry.label }}
            <span
              v-if="entry.field.required"
              class="required-label"
            >必填</span>
            <span
              v-if="entry.field.unit"
              class="unit-label"
            >{{ entry.field.unit }}</span>
          </span>
          <textarea
            v-if="entry.field.type === 'TEXTAREA'"
            :aria-label="entry.label"
            :required="entry.field.required"
            :disabled="disabled"
            :value="String(modelValue[entry.path] ?? '')"
            rows="3"
            @input="setInputValue(entry, $event)"
          />
          <input
            v-else-if="entry.field.type === 'BOOLEAN'"
            :aria-label="entry.label"
            :required="entry.field.required"
            :disabled="disabled"
            type="checkbox"
            :checked="modelValue[entry.path] === true"
            @change="setInputValue(entry, $event)"
          >
          <select
            v-else-if="entry.field.type === 'ENUM' || entry.field.type === 'DICT'"
            :aria-label="entry.label"
            :required="entry.field.required"
            :disabled="disabled"
            :multiple="entry.field.multiple === true"
            :value="modelValue[entry.path] ?? (entry.field.multiple ? [] : '')"
            @change="setChoiceValue(entry, $event)"
          >
            <option
              v-if="!entry.field.multiple"
              value=""
            >请选择</option>
            <option
              v-for="option in optionsFor(entry)"
              :key="option.code"
              :value="option.code"
            >{{ option.name }}</option>
          </select>
          <input
            v-else
            :aria-label="entry.label"
            :required="entry.field.required"
            :disabled="disabled"
            :type="entry.field.type === 'FILE' ? 'file' : controlType(entry.field.type)"
            :multiple="entry.field.type === 'FILE' || entry.field.multiple === true"
            :step="entry.field.type === 'NUMBER' || entry.field.type === 'INTEGER' ? stepFor(entry.field) : undefined"
            :min="entry.field.min"
            :max="entry.field.max"
            :placeholder="entry.field.type === 'DATETIME' ? 'ISO 8601，例如 2026-10-08T14:30:00+08:00' : undefined"
            :value="entry.field.type === 'FILE' ? undefined : String(modelValue[entry.path] ?? '')"
            @input="setInputValue(entry, $event)"
            @change="entry.field.type === 'FILE' ? setInputValue(entry, $event) : undefined"
          >
          <span
            v-if="entry.field.help"
            class="field-help"
          >{{ entry.field.help }}</span>
        </label>
      </div>
    </section>
  </div>
</template>

<style scoped>
.dynamic-form {
  display: grid;
  gap: 16px;
}

.field-section {
  border: 1px solid var(--c-line);
  background: var(--c-surface);
}

.field-section h3 {
  margin: 0;
  padding: 10px 12px;
  border-bottom: 1px solid var(--c-line);
  background: var(--c-surface-2);
  font-size: 13px;
  font-weight: 600;
}

.field-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px 18px;
  padding: 14px;
}

.dynamic-field {
  display: grid;
  min-width: 0;
  gap: 6px;
  color: var(--c-text);
}

.field-label {
  display: flex;
  align-items: baseline;
  gap: 8px;
  font-size: 13px;
}

.required-label,
.unit-label,
.field-help {
  color: var(--c-text-2);
  font-size: 11px;
}

.field-help {
  line-height: 1.45;
}

.dynamic-field input:not([type="checkbox"]):not([type="file"]),
.dynamic-field textarea,
.dynamic-field select {
  width: 100%;
  min-height: 36px;
  padding: 7px 9px;
  border: 1px solid var(--c-line-strong);
  border-radius: 2px;
  background: var(--c-surface);
  color: var(--c-text);
}

.dynamic-field input[type="checkbox"] {
  width: 18px;
  height: 18px;
  margin: 0;
  accent-color: var(--c-ink);
}

.dynamic-field input[type="file"] {
  width: 100%;
  min-height: 36px;
  padding: 5px;
  border: 1px solid var(--c-line-strong);
  background: var(--c-surface);
}

.empty-fields {
  margin: 0;
  padding: 14px;
  color: var(--c-text-2);
}

@media (max-width: 760px) {
  .field-grid {
    grid-template-columns: 1fr;
  }
}
</style>
