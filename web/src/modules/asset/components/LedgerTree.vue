<script setup lang="ts">
import { computed, watch } from "vue";
import { useQuery } from "@tanstack/vue-query";
import { getLedgerNode, type LedgerTreeKind } from "@/api/asset";
import { isAssetId } from "../use-ledger-filters";
import AssetReadState from "./AssetReadState.vue";
import AssemblyDetail from "./AssemblyDetail.vue";
import LedgerNodes from "./LedgerNodes.vue";
import LocationOwnership from "./LocationOwnership.vue";
import AssetLabelButton from "./AssetLabelButton.vue";
import { labelTarget, useLabelBatch } from "../use-label-batch";

const props = defineProps<{ kind: LedgerTreeKind; selected?: string; labelScope?: string }>();
const emit = defineEmits<{
  select: [id?: string];
  locate: [id: string];
  verified: [node?: { id: string; level: number } | null];
}>();
const location = computed(() => props.kind === "location");
const batch = useLabelBatch("location", computed(() => location.value ? props.labelScope : undefined));
const title = computed(() => location.value ? "位置树" : "设备分类");

// 从一页通直达也只有节点 ID。按当前权限复核名称和路径，不复用上次显示过的节点文字。
const selectedNode = useQuery({
  queryKey: computed(() => ["asset", "ledger-node", props.kind, props.selected] as const),
  queryFn: async ({ queryKey: [, , kind, id], signal }) => {
    if (!isAssetId(id)) throw new Error("请重新选择查询范围。");
    const row = await getLedgerNode(kind, id, signal);
    if (row.id !== id) throw new Error("未能核对查询范围，请重新选择。");
    return row;
  },
  enabled: computed(() => isAssetId(props.selected)),
  staleTime: 0,
});
const node = computed(() => selectedNode.isSuccess.value && !selectedNode.isFetching.value
  && !selectedNode.isPaused.value && selectedNode.data.value?.id === props.selected ? selectedNode.data.value : undefined);
// 仅通知已复核的分类层级。读取期间撤回旧节点，失败与等待分开处理。
watch([node, selectedNode.isError], ([row, failed]) => {
  if (location.value) return;
  emit("verified", row && "level" in row && row.level && isAssetId(row.id)
    ? { id: row.id, level: row.level } : failed || row ? null : undefined);
}, { immediate: true });
const ancestors = computed(() => {
  const path = node.value?.path?.split("/").filter(isAssetId) ?? [];
  return path.at(-1) === props.selected ? path.slice(0, -1) : [];
});
const label = computed(() => batch.enabled && node.value ? labelTarget("location", node.value) : undefined);
</script>

<template>
  <section
    class="ledger-tree panel"
    :data-page-code="location ? 'asset.location.tree' : undefined"
    :aria-label="title"
  >
    <header>
      <h2>{{ title }}</h2>
      <button
        type="button"
        :aria-pressed="!selected"
        @click="$emit('select')"
      >
        {{ location ? "全部位置" : "全部分类" }}
      </button>
    </header>
    <div
      v-if="batch.enabled"
      class="labels"
    >
      <AssetLabelButton
        kind="location"
        :items="batch.items"
      />
    </div>
    <div
      v-if="selected"
      class="chosen"
      aria-live="polite"
    >
      <AssetReadState
        allowed
        :loading="selectedNode.isFetching.value"
        :paused="selectedNode.isPaused.value"
        :error="selectedNode.error.value"
        @retry="selectedNode.refetch()"
      >
        <template v-if="node">
          已选：
          <span
            v-if="'tagNo' in node && node.tagNo"
            class="font-mono"
          >{{ node.tagNo }}</span>
          {{ node.name || node.code || "未提供名称" }}
          <AssetLabelButton
            v-if="label"
            single
            kind="location"
            :items="[label]"
          />
        </template>
      </AssetReadState>
    </div>
    <AssemblyDetail
      v-if="location && node && 'nodeType' in node && (node.nodeType === 'TAG' || node.nodeType === 'SUB_TAG')"
      :key="node.id"
      :node="node"
      @locate="$emit('locate', $event)"
    />
    <LocationOwnership
      v-if="location && node && 'nodeType' in node && node.nodeType"
      :key="node.id"
      :node="node"
    />
    <div class="branches">
      <LedgerNodes
        :batch="batch"
        :kind="kind"
        :selected="selected"
        :ancestors="ancestors"
        @select="$emit('select', $event)"
      />
    </div>
  </section>
</template>

<style scoped>
.ledger-tree { min-width: 0; overflow-wrap: anywhere; font-size: 13px; }
header { display: flex; align-items: center; justify-content: space-between; min-height: 44px; padding: 0 12px; border-bottom: 1px solid var(--c-line); }
h2 { margin: 0; font-size: 14px; }
button { color: var(--c-ink); background: transparent; border: 0; font-size: 12px; padding: 6px 4px; cursor: pointer; }
button[aria-pressed=true] { font-weight: 700; }
.chosen { background: var(--c-surface-2); border-bottom: 1px solid var(--c-line); padding: 8px 12px; color: var(--c-text-2); line-height: 1.5; }
.chosen :deep(p) { margin: 0; }
.labels { padding: 8px 12px; border-bottom: 1px solid var(--c-line); }
.chosen :deep(.el-button) { margin-block: 4px; }
.branches { padding: 5px; max-height: 38vh; overflow: auto; }
</style>
