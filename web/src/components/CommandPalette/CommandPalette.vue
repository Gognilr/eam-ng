<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from "vue";
import { useQuery } from "@tanstack/vue-query";
import { useRouter } from "vue-router";
import type { components } from "@/api/generated/schema";
import { searchDocuments } from "@/api/search";
import { errorMessage } from "@/api/problem";
import { flattenMenuTree, localRegisteredRoute } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";
import { hitRoute } from "@/modules/search/hit-route";

type Menu = NonNullable<components["schemas"]["CurrentUser"]["menus"]>[number];
type SearchHit = components["schemas"]["Hit"];

const props = defineProps<{ modelValue: boolean; menus: Menu[] }>();
const emit = defineEmits<{ "update:modelValue": [value: boolean] }>();
const router = useRouter();
const auth = useAuthStore();
const opened = ref(props.modelValue);
const queryText = ref("");
const selected = ref(0);
const searchInput = ref<HTMLInputElement>();
const dialog = ref<HTMLElement>();
let opener: HTMLElement | undefined;
let keepTerm = false;
watch(() => auth.user, () => {
  queryText.value = "";
  opened.value = false;
}, { deep: true, flush: "sync" });
watch(queryText, () => { selected.value = 0; });

watch(() => props.modelValue, (value) => { opened.value = value; });
watch(opened, async (value) => {
  emit("update:modelValue", value);
  if (value) {
    opener = document.activeElement instanceof HTMLElement ? document.activeElement : undefined;
    await nextTick();
    searchInput.value?.focus();
    searchInput.value?.select();
  } else {
    if (!keepTerm) queryText.value = "";
    keepTerm = false;
    selected.value = 0;
    opener?.focus();
  }
}, { immediate: true });

const result = useQuery({
  queryKey: computed(() => ["command-search", queryText.value.trim()] as const),
  queryFn: ({ queryKey: [, term] }) => searchDocuments(term, [], 0),
  staleTime: 0,
  enabled: computed(() => opened.value && Boolean(queryText.value.trim())),
});

const groupLabels: Record<string, string> = {
  EQUIPMENT: "设备",
  RECORD: "单据",
  DOCUMENT: "规程与文档",
};
const hits = computed(() => opened.value && queryText.value.trim() && result.isSuccess.value
  && !result.isPaused.value && !result.isFetching.value ? result.data.value?.items ?? [] : []);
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
const selectableHits = computed(() => groups.value.flatMap((group) => group.items).filter(hitRoute));

function move(delta: number): void {
  const count = selectableHits.value.length;
  selected.value = count ? (selected.value + delta + count) % count : 0;
  void nextTick(() => dialog.value?.querySelector(".palette-item.selected")?.scrollIntoView?.({ block: "nearest" }));
}

function cycleFocus(event: KeyboardEvent): void {
  const buttons = dialog.value?.querySelectorAll<HTMLButtonElement>("button:not(:disabled)");
  const first = searchInput.value;
  const last = buttons?.[buttons.length - 1] ?? first;
  if (event.shiftKey && event.target === first) {
    event.preventDefault();
    last?.focus();
  } else if (!event.shiftKey && event.target === last) {
    event.preventDefault();
    first?.focus();
  }
}

function setOpen(value: boolean): void {
  opened.value = value;
}

function equipmentHint(hit: SearchHit): string {
  const text = hit.snippet?.trim() ?? "";
  const suffix = " " + hit.title;
  return hit.title && text.endsWith(suffix) ? text.slice(0, -suffix.length) : text;
}

function openHit(hit: SearchHit): void {
  const route = hitRoute(hit);
  if (!route) return;
  keepTerm = true;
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
  if (event.isComposing) return;
  if ((event.ctrlKey || event.metaKey) && event.key.toLowerCase() === "k") {
    event.preventDefault();
    setOpen(!opened.value);
    return;
  }
  if (!opened.value) return;
  if (event.key === "Escape") {
    event.preventDefault();
    setOpen(false);
  } else if (event.key === "Tab") {
    cycleFocus(event);
  } else if (event.target !== searchInput.value && event.target !== document) {
    // 聚焦到按钮时，让浏览器原生 Enter 激活该按钮，而不是检索列表第一项。
    return;
  } else if (event.key === "ArrowDown" || event.key === "ArrowUp") {
    event.preventDefault();
    move(event.key === "ArrowDown" ? 1 : -1);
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
      ref="dialog"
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
        v-else-if="result.isPaused.value"
        class="palette-status"
        role="status"
      >
        网络已断开，恢复连接后再检索。
      </p>
      <p
        v-else-if="result.isFetching.value"
        class="palette-status"
        role="status"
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
          v-for="hit in group.items"
          :key="`${hit.docType}:${hit.docId}`"
          type="button"
          class="palette-item"
          :class="{ selected: selectableHits[selected] === hit }"
          :disabled="!hitRoute(hit)"
          @mouseenter="hitRoute(hit) && (selected = selectableHits.indexOf(hit))"
          @click="openHit(hit)"
        >
          <span class="palette-item-title">
            {{ hit.title || hit.docId }}
            <small
              v-if="hit.docType === 'EQUIPMENT' && hit.snippet"
              class="font-mono"
            >
              {{ equipmentHint(hit) }}
            </small>
          </span>
          <span class="palette-item-meta">{{ !hitRoute(hit) ? "入口不可用" : hit.docType === "EQUIPMENT" ? "设备档案" : hit.docType }}</span>
          <span
            v-if="selectableHits[selected] === hit"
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
        v-if="queryText.trim() && result.isSuccess.value && !result.isPaused.value && !result.isFetching.value && groups.length === 0"
        class="palette-status"
        role="status"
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
.palette-search:focus-within { box-shadow: inset 0 -2px var(--c-ink); }
.palette-search input { width: 100%; min-width: 0; border: 0; outline: none; background: transparent; color: var(--c-text); font: inherit; }
.palette-search kbd { border: 1px solid var(--c-line); padding: 2px 6px; color: var(--c-text-2); font-size: 11px; }
.palette-group { padding: 8px 0; border-bottom: 1px solid var(--c-line); }
.palette-group h2 { margin: 0; padding: 5px 14px; color: var(--c-text-2); font-size: 11px; font-weight: 600; }
.palette-item { display: flex; width: 100%; align-items: center; justify-content: space-between; gap: 12px; border: 0; background: transparent; padding: 9px 14px; color: var(--c-text); text-align: left; cursor: pointer; }
.palette-item:hover, .palette-item.selected { background: var(--c-surface-2); }
.palette-item { scroll-margin-block-start: 60px; }
.palette-item:disabled { cursor: default; opacity: .62; }
.palette-item-title { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.palette-item-title small { display: block; color: var(--c-text-2); overflow: hidden; text-overflow: ellipsis; }
.palette-item-meta { flex: 0 0 auto; color: var(--c-text-2); font-size: 11px; }
.palette-error, .palette-status { padding: 12px 14px; color: var(--c-text-2); font-size: 12px; }
.palette-error { color: var(--c-alarm); }
.visually-hidden { position: absolute; width: 1px; height: 1px; overflow: hidden; clip: rect(0, 0, 0, 0); white-space: nowrap; }
</style>
