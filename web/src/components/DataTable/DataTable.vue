<script setup lang="ts">
import { computed, getCurrentInstance, ref } from "vue";

export type DataColumn = { key: string; label: string; sortable?: boolean };
export type DataRow = Record<string, unknown>;

const props = defineProps<{
  columns: DataColumn[];
  rows: DataRow[];
  exportable?: boolean;
  emptyText?: string;
}>();
const emit = defineEmits(["sort-change", "export"]);
const instance = getCurrentInstance();
const previousSort = ref<{ key: string; order: "ascending" | "descending" } | null>(null);
const canExport = computed(() =>
  Boolean(props.exportable && instance?.vnode.props?.onExport),
);

function sort(key: string): void {
  const order = previousSort.value?.key === key && previousSort.value.order === "ascending" ? "descending" : "ascending";
  previousSort.value = { key, order };
  emit("sort-change", { key, order });
}
</script>

<template>
  <div class="data-table-wrap">
    <div
      v-if="canExport"
      class="table-tools"
    >
      <button
        type="button"
        aria-label="导出当前结果"
        @click="emit('export')"
      >
        导出
      </button>
    </div>
    <table class="data-table">
      <thead>
        <tr>
          <th
            v-for="column in columns"
            :key="column.key"
            scope="col"
          >
            <button
              v-if="column.sortable"
              type="button"
              :aria-label="`按${column.label}排序`"
              @click="sort(column.key)"
            >
              {{ column.label }}
            </button>
            <span v-else>{{ column.label }}</span>
          </th>
        </tr>
      </thead>
      <tbody>
        <tr
          v-for="(row, rowIndex) in rows"
          :key="String(row.id ?? rowIndex)"
        >
          <td
            v-for="column in columns"
            :key="column.key"
          >
            <slot
              :name="`cell-${column.key}`"
              :row="row"
              :value="row[column.key]"
            >
              {{ row[column.key] == null ? "" : String(row[column.key]) }}
            </slot>
          </td>
        </tr>
        <tr v-if="rows.length === 0">
          <td
            :colspan="Math.max(1, columns.length)"
            class="empty-cell"
          >
            <span role="status">{{ emptyText ?? "暂无数据" }}</span>
          </td>
        </tr>
      </tbody>
    </table>
  </div>
</template>

<style scoped>
.data-table-wrap { min-width: 0; overflow-x: auto; }
.table-tools { display: flex; justify-content: flex-end; padding-bottom: 8px; }
.table-tools button, th button { border: 0; background: transparent; color: inherit; font: inherit; cursor: pointer; }
.data-table { width: 100%; border-collapse: collapse; text-align: left; }
.data-table th, .data-table td { border-bottom: 1px solid var(--c-line); padding: 10px 8px; vertical-align: top; }
.data-table th { color: var(--c-text-2); font-size: 12px; font-weight: 600; }
.empty-cell { padding: 24px 8px; color: var(--c-text-2); text-align: center; }
</style>
