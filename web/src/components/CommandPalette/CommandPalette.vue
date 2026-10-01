<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from "vue";
import { useQuery } from "@tanstack/vue-query";
import { useRouter } from "vue-router";
import type { components } from "@/api/generated/schema";
import { searchDocuments } from "@/api/search";
import { errorMessage } from "@/api/problem";
import { flattenMenuTree, localRegisteredRoute } from "@/app/router";

type Menu = NonNullable<components["schemas"]["CurrentUser"]["menus"]>[number];
type SearchHit = components["schemas"]["Hit"];

const props = defineProps<{ modelValue: boolean; menus: Menu[] }>();
const emit = defineEmits<{ "update:modelValue": [value: boolean] }>();
const router = useRouter();
const opened = ref(props.modelValue);
const queryText = ref("");
const selected = ref(0);
const searchInput = ref<HTMLInputElement>();

watch(() => props.modelValue, (value) => { opened.value = value; });
watch(opened, async (value) => {
  emit("update:modelValue", value);
  if (value) {
    await nextTick();
    searchInput.value?.focus();
  } else {
    queryText.value = "";
    selected.value = 0;
  }
});

const result = useQuery({
  queryKey: computed(() => ["command-search", queryText.value.trim()]),
  queryFn: () => searchDocuments(queryText.value.trim(), [], 0),
  enabled: computed(() => opened.value && Boolean(queryText.value.trim())),
});

const groupLabels: Record<string, string> = {
  EQUIPMENT: "设备",
  RECORD: "单据",
  DOCUMENT: "规程与文档",
};
const hits = computed(() => result.data.value?.items ?? []);
const groups = computed(() =>
  ["EQUIPMENT", "RECORD", "DOCUMENT"].map((group) => ({
    group,
    label: groupLabels[group],
    items: hits.value.filter((hit) => hit.group === group),
  })).filter((group) => group.items.length > 0),
);
const commands = computed(() =>
  flattenMenuTree(props.menus)
    .filter((menu) => localRegisteredRoute(menu.routePath))
    .map((menu) => ({
      code: menu.code ?? "",
      name: menu.name ?? menu.code ?? "功能",
      route: localRegisteredRoute(menu.routePath) as string,
      depth: menu.depth,
    })),
);
const selectableHits = computed(() => groups.value.flatMap((group) => group.items));

function setOpen(value: boolean): void {
  opened.value = value;
}

function openHit(hit: SearchHit): void {
  const route = localRegisteredRoute(hit.detailRoute);
  if (!route) return;
  setOpen(false);
  void router.push(route);
}

function openCommand(route: string): void {
  const safeRoute = localRegisteredRoute(route);
  if (!safeRoute) return;
  setOpen(false);
  void router.push(safeRoute);
}

function onKeydown(event: KeyboardEvent): void {
  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === "k") {
    event.preventDefault();
    setOpen(!opened.value);
    return;
  }
  if (!opened.value) return;
  if (event.key === "Escape") {
    event.preventDefault();
    setOpen(false);
  } else if (event.key === "ArrowDown") {
    event.preventDefault();
    selected.value = selectableHits.value.length
      ? (selected.value + 1) % selectableHits.value.length
      : 0;
  } else if (event.key === "ArrowUp") {
    event.preventDefault();
    selected.value = selectableHits.value.length
      ? (selected.value - 1 + selectableHits.value.length) % selectableHits.value.length
      : 0;
  } else if (event.key === "Enter" && selectableHits.value.length) {
    event.preventDefault();
    const hit = selectableHits.value[selected.value] ?? selectableHits.value[0];
    if (hit) openHit(hit);
  }
}

onMounted(() => document.addEventListener("keydown", onKeydown));
onBeforeUnmount(() => document.removeEventListener("keydown", onKeydown));
</script>

<template>
  <div
    v-if="opened"
    class="palette-backdrop"
    @click.self="setOpen(false)"
  >
    <section
      class="command-palette"
      role="dialog"
      aria-modal="true"
      aria-label="全局命令面板"
    >
      <label class="palette-search">
        <span class="visually-hidden">全局搜索</span>
        <input
          ref="searchInput"
          v-model="queryText"
          aria-label="全局搜索"
          type="search"
          autocomplete="off"
          placeholder="搜索可访问的单据、设备和规程…"
        >
        <kbd>Esc</kbd>
      </label>

      <p
        v-if="result.error.value"
        class="palette-error"
        role="alert"
      >
        {{ errorMessage(result.error.value) }}
      </p>
      <p
        v-else-if="result.isFetching.value"
        class="palette-status"
      >
        正在检索…
      </p>

      <div
        v-for="group in groups"
        :key="group.group"
        class="palette-group"
      >
        <h2>{{ group.label }}</h2>
        <button
          v-for="(hit, index) in group.items"
          :key="`${hit.docType}:${hit.docId}`"
          type="button"
          class="palette-item"
          :class="{ selected: selectableHits[selected] === hit }"
          :disabled="!localRegisteredRoute(hit.detailRoute)"
          @mouseenter="selected = selectableHits.indexOf(hit)"
          @click="openHit(hit)"
        >
          <span class="palette-item-title">{{ hit.title }}</span>
          <span class="palette-item-meta">{{ hit.docType }}</span>
          <span
            v-if="index === selected"
            class="visually-hidden"
          >已选中</span>
        </button>
      </div>

      <section
        v-if="commands.length"
        class="palette-group"
      >
        <h2>操作</h2>
        <button
          v-for="command in commands"
          :key="command.code"
          type="button"
          class="palette-item"
          :style="{ paddingLeft: `${14 + command.depth * 14}px` }"
          @click="openCommand(command.route)"
        >
          <span class="palette-item-title">{{ command.name }}</span>
          <span class="palette-item-meta">打开页面</span>
        </button>
      </section>
      <p
        v-if="queryText.trim() && !result.isFetching.value && groups.length === 0 && !result.error.value"
        class="palette-status"
      >
        没有可访问的匹配结果
      </p>
    </section>
  </div>
</template>

<style scoped>
.palette-backdrop { position: fixed; z-index: 1000; inset: 0; display: flex; align-items: flex-start; justify-content: center; padding: 12vh 18px 24px; background: rgb(20 21 19 / 58%); }
.command-palette { width: min(680px, 100%); max-height: 76vh; overflow: auto; border: 1px solid var(--c-line); background: var(--c-surface); box-shadow: 0 16px 42px rgb(0 0 0 / 22%); }
.palette-search { position: sticky; top: 0; display: flex; align-items: center; gap: 12px; border-bottom: 1px solid var(--c-line); background: var(--c-surface); padding: 14px 16px; }
.palette-search input { width: 100%; border: 0; outline: none; background: transparent; color: var(--c-text); font: inherit; }
.palette-search kbd { border: 1px solid var(--c-line); padding: 2px 6px; color: var(--c-text-2); font-size: 11px; }
.palette-group { padding: 8px 0; border-bottom: 1px solid var(--c-line); }
.palette-group h2 { margin: 0; padding: 5px 14px; color: var(--c-text-2); font-size: 11px; font-weight: 600; }
.palette-item { display: flex; width: 100%; align-items: center; justify-content: space-between; gap: 12px; border: 0; background: transparent; padding: 9px 14px; color: var(--c-text); text-align: left; cursor: pointer; }
.palette-item:hover, .palette-item.selected { background: var(--c-surface-2); }
.palette-item:disabled { cursor: default; opacity: .62; }
.palette-item-title { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.palette-item-meta { flex: 0 0 auto; color: var(--c-text-2); font-size: 11px; }
.palette-error, .palette-status { padding: 12px 14px; color: var(--c-text-2); font-size: 12px; }
.palette-error { color: var(--c-alarm); }
.visually-hidden { position: absolute; width: 1px; height: 1px; overflow: hidden; clip: rect(0, 0, 0, 0); white-space: nowrap; }
</style>
