<script setup lang="ts">
import { reactive, watch } from "vue";

export type SearchField = {
  key: string;
  label: string;
  placeholder?: string;
  advanced?: boolean;
};

const props = defineProps<{
  modelValue: Record<string, string>;
  fields: SearchField[];
  submitLabel?: string;
}>();
const emit = defineEmits(["update:modelValue", "submit"]);
const values = reactive<Record<string, string>>({ ...props.modelValue });

watch(
  () => props.modelValue,
  (model) => {
    for (const key of Object.keys(values)) delete values[key];
    Object.assign(values, model);
  },
  { deep: true },
);

function update(key: string, value: string): void {
  values[key] = value;
  emit("update:modelValue", { ...values });
}

function submit(): void {
  const value = { ...values };
  emit("update:modelValue", value);
  emit("submit", value);
}
</script>

<template>
  <form
    class="search-form"
    @submit.prevent="submit"
  >
    <label
      v-for="field in fields"
      :key="field.key"
      class="search-field"
    >
      <span>{{ field.label }}</span>
      <input
        type="text"
        :aria-label="field.label"
        :placeholder="field.placeholder"
        :value="values[field.key] ?? ''"
        @input="update(field.key, ($event.target as HTMLInputElement).value)"
      >
    </label>
    <button type="submit">
      {{ submitLabel ?? "查询" }}
    </button>
  </form>
</template>

<style scoped>
.search-form { display: flex; flex-wrap: wrap; align-items: end; gap: 10px; }
.search-field { display: grid; min-width: 160px; gap: 5px; color: var(--c-text-2); font-size: 12px; }
.search-field input { min-height: 34px; border: 1px solid var(--c-line); background: var(--c-surface); padding: 0 9px; color: var(--c-text); font: inherit; }
.search-form button { min-height: 34px; border: 1px solid var(--c-frame); background: var(--c-frame); padding: 0 13px; color: #fff; cursor: pointer; }
</style>
