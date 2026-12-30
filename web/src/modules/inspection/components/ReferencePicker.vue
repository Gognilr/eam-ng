<script setup lang="ts">
import { computed, ref, watch } from "vue";
import PageList from "@/components/PageList/PageList.vue";
import { pageSize, useInspectionRead } from "../requests";
import { readReferences, type Choice, type ReferenceKind } from "../references";

const props = defineProps<{
  kind: ReferenceKind;
  caption: string;
  selected?: Choice;
  parentId?: string;
  clearable?: boolean;
  add?: boolean;
}>();
const emit = defineEmits<{ select: [Choice]; clear: [] }>();
const open = ref(false);
const path = ref<Choice[]>([]);
const page = ref(1);
const search = ref("");
const submitted = ref("");
const canSearchServer = computed(() =>
  ["person", "checkpoint", "task-route", "plan-route", "plan-group"].includes(props.kind),
);
const canSearchLocal = computed(() => ["org", "team", "post", "switch"].includes(props.kind));
const { data, busy, failure, refresh } = useInspectionRead(
  () =>
    open.value
      ? {
          kind: props.kind,
          parentId: path.value.at(-1)?.id ?? props.parentId,
          page: page.value,
          q: submitted.value || undefined,
        }
      : undefined,
  ({ kind, parentId, page, q }, signal) =>
    readReferences(kind, parentId, { page, size: pageSize, q }, signal),
  false,
);
const rows = computed(() => {
  const items = data.value?.items ?? [];
  const filter = search.value.trim().toLocaleLowerCase();
  return canSearchLocal.value && filter
    ? items.filter((row) => row.label.toLocaleLowerCase().includes(filter))
    : items;
});
const total = computed(() => (canSearchLocal.value ? 0 : (data.value?.total ?? 0)));

watch(
  () => [props.kind, props.parentId],
  () => {
    open.value = false;
    path.value = [];
    search.value = submitted.value = "";
    page.value = 1;
  },
  { flush: "sync" },
);

function select(row: Choice) {
  emit("select", row);
  open.value = false;
}

function filter() {
  page.value = 1;
  submitted.value = search.value.trim();
}

function goTo(row: Choice) {
  page.value = 1;
  path.value = [...path.value, row];
}
</script>

<template>
  <div class="inspection-picker">
    <span>{{ caption }} · {{ selected?.label ?? "未选择" }}</span>
    <button
      type="button"
      :aria-expanded="open"
      @click="open = !open"
    >
      {{ open ? "收起" : add ? "添加" + caption : "选择" + caption }}
    </button>
    <button
      v-if="selected && clearable"
      type="button"
      @click="emit('clear')"
    >
      清除
    </button>
    <PageList
      v-if="open"
      :title="'选择' + caption"
      heading-level="h2"
      :page="page"
      :page-size="pageSize"
      :total="total"
      @page-change="page = $event"
    >
      <template
        v-if="canSearchServer || canSearchLocal || path.length"
        #filters
      >
        <div class="inspection-line">
          <button
            v-if="path.length"
            type="button"
            @click="path = path.slice(0, -1)"
          >
            返回上一级
          </button>
          <span v-if="path.length">{{ path.map((row) => row.label).join(" / ") }}</span>
          <input
            v-if="canSearchServer || canSearchLocal"
            v-model="search"
            :aria-label="'查找' + caption"
            placeholder="按编码或名称查找"
            @keydown.enter.stop.prevent="filter"
          >
          <button
            v-if="canSearchServer"
            type="button"
            @click="filter"
          >
            查询
          </button>
        </div>
      </template>
      <p
        v-if="busy"
        role="status"
      >
        正在读取选项…
      </p>
      <p
        v-else-if="failure"
        role="alert"
      >
        {{ failure }}
        <button
          type="button"
          @click="refresh"
        >
          重试
        </button>
      </p>
      <p v-else-if="!rows.length">
        没有可选{{ caption }}。
      </p>
      <ul
        v-else
        class="inspection-options"
      >
        <li
          v-for="row in rows"
          :key="row.id"
        >
          <span>{{ row.label }}</span>
          <button
            v-if="row.selectable"
            type="button"
            @click="select(row)"
          >
            选用
          </button>
          <button
            v-if="row.branch"
            type="button"
            @click="goTo(row)"
          >
            查看下级
          </button>
        </li>
      </ul>
    </PageList>
  </div>
</template>
