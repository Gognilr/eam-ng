<script setup lang="ts">
import { computed } from "vue";

const props = defineProps<{
  title: string;
  page: number;
  pageSize: number;
  total: number;
  headingLevel?: "h1" | "h2";
}>();
const emit = defineEmits(["page-change"]);
const pageCount = computed(() => Math.max(1, Math.ceil(props.total / Math.max(1, props.pageSize))));

function nextPage(): void {
  emit("page-change", props.page + 1);
}
</script>

<template>
  <section class="page-list">
    <header class="page-list-heading">
      <component
        :is="headingLevel ?? 'h1'"
        class="page-list-title"
      >
        {{ title }}
      </component>
      <div class="page-list-toolbar">
        <slot name="toolbar" />
      </div>
    </header>
    <div
      v-if="$slots.filters"
      class="page-list-filters"
    >
      <slot name="filters" />
    </div>
    <div class="page-list-content">
      <slot />
    </div>
    <footer
      v-if="pageCount > 1"
      class="page-list-pagination"
      aria-label="分页"
    >
      <button
        type="button"
        aria-label="上一页"
        :disabled="page <= 1"
        @click="emit('page-change', page - 1)"
      >
        上一页
      </button>
      <span>{{ page }} / {{ pageCount }} · 共 {{ total }} 项</span>
      <button
        type="button"
        aria-label="下一页"
        :disabled="page >= pageCount"
        @click="nextPage"
      >
        下一页
      </button>
    </footer>
  </section>
</template>

<style scoped>
.page-list { min-width: 0; border: 1px solid var(--c-line); background: var(--c-surface); }
.page-list-heading { display: flex; min-height: 52px; align-items: center; justify-content: space-between; gap: 14px; border-bottom: 1px solid var(--c-line); padding: 0 16px; }
.page-list-title { margin: 0; font-size: 16px; font-weight: 600; }
.page-list-toolbar { display: flex; align-items: center; gap: 8px; }
.page-list-filters, .page-list-content { padding: 14px 16px; }
.page-list-filters { border-bottom: 1px solid var(--c-line); }
.page-list-pagination { display: flex; align-items: center; justify-content: flex-end; gap: 12px; border-top: 1px solid var(--c-line); padding: 10px 16px; color: var(--c-text-2); font-size: 12px; }
.page-list-pagination button { border: 1px solid var(--c-line); background: transparent; color: inherit; padding: 5px 9px; cursor: pointer; }
.page-list-pagination button:disabled { cursor: default; opacity: .5; }
</style>
