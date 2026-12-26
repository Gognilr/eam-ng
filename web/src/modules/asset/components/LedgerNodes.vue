<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { useQuery } from "@tanstack/vue-query";
import { listLedgerNodes, type LedgerTreeKind } from "@/api/asset";
import { isAssetId } from "../use-ledger-filters";
import AssetReadState from "./AssetReadState.vue";
import { labelTarget, type LabelBatch } from "../use-label-batch";

const props = defineProps<{
  kind: LedgerTreeKind;
  parentId?: string;
  selected?: string;
  ancestors: string[];
  batch: LabelBatch;
}>();
defineEmits<{ select: [id: string] }>();
const opened = ref(new Set<string>());
watch(() => props.ancestors, (ids) => {
  for (const id of ids) opened.value.add(id);
}, { immediate: true });
function toggle(id: string) {
  if (opened.value.has(id)) opened.value.delete(id);
  else opened.value.add(id);
}

const children = useQuery({
  queryKey: computed(() => ["asset", "ledger-tree", props.kind, props.parentId] as const),
  queryFn: async ({ queryKey: [, , kind, parentId] }) => {
    const rows = await listLedgerNodes(kind, parentId);
    return rows.map((row) => {
      if (!isAssetId(row.id) || (row.parentId ?? undefined) !== parentId || row.id === parentId) {
        throw new Error("未能核对层级，请重新读取。");
      }
      const tag = "tagNo" in row ? row.tagNo : undefined;
      const name = row.name || row.code || "未提供名称";
      return {
        id: row.id, tag, name, label: tag ? tag + " " + name : name,
        target: kind === "location" ? labelTarget("location", row) : undefined,
        // hardcode-ok: 主数据标准第 5 节：三级分类为子类。主位号仍可有附属位号。
        leaf: ("level" in row && row.level === 3) || ("nodeType" in row && row.nodeType === "SUB_TAG"),
        stopped: ("enabled" in row && row.enabled === false) || ("status" in row && row.status === "DISABLED"),
      };
    });
  },
  staleTime: 0,
});
// 收起或重读后不得保留不可见的子节点。
function removeHidden() {
  const ids = new Set(children.data.value?.map((child) => child.id.toLowerCase()));
  if (props.batch.items.some((item) => ids.has(item.id)))
    props.batch.replace(props.batch.items.filter((item) => !ids.has(item.id)));
}
watch(children.isFetching, (fetching) => { if (fetching) removeHidden(); }, { flush: "sync" });
onBeforeUnmount(removeHidden);
const chosen = computed({
  get: () => props.batch.items,
  set: (items) => props.batch.replace(items),
});
</script>

<template>
  <AssetReadState
    allowed
    :loading="children.isFetching.value"
    :paused="children.isPaused.value"
    :error="children.error.value"
    @retry="children.refetch()"
  >
    <ul v-if="children.isSuccess.value && children.data.value?.length">
      <li
        v-for="node in children.data.value"
        :key="node.id"
      >
        <div
          class="branch"
          :class="{ selected: selected === node.id }"
        >
          <input
            v-if="batch.enabled && node.target"
            v-model="chosen"
            type="checkbox"
            :value="node.target"
            :aria-label="'勾选 ' + node.target.code"
          >
          <button
            v-if="!node.leaf"
            class="toggle"
            type="button"
            :aria-label="(opened.has(node.id) ? '收起 ' : '展开 ') + node.label"
            :aria-expanded="opened.has(node.id)"
            @click="toggle(node.id)"
          />
          <button
            type="button"
            class="choice"
            :aria-pressed="selected === node.id"
            :data-node="node.id"
            @click="$emit('select', node.id)"
          >
            <span
              v-if="node.tag"
              class="font-mono"
            >{{ node.tag }}</span>
            {{ node.name }}<span v-if="node.stopped">（停用）</span>
            <span
              v-if="batch.enabled && node.target"
              class="code font-mono"
            >{{ node.target.code }}</span>
          </button>
        </div>
        <LedgerNodes
          v-if="opened.has(node.id) && !node.leaf"
          :batch="batch"
          :kind="kind"
          :parent-id="node.id"
          :selected="selected"
          :ancestors="ancestors"
          @select="$emit('select', $event)"
        />
      </li>
    </ul>
    <p
      v-else-if="children.isSuccess.value"
      role="status"
    >
      {{ parentId ? "无可查看的下级。" : "暂无可查看的节点，可直接检索设备。" }}
    </p>
  </AssetReadState>
</template>

<style scoped>
ul { margin: 0; padding: 0; list-style: none; }
li > ul { padding-left: 7px; margin-left: 12px; border-left: 1px solid var(--c-line); }
p { margin: 6px 8px; color: var(--c-text-2); font-size: 12px; }
li > p { padding-left: 16px; }
.branch { display: flex; align-items: center; min-height: 36px; border-radius: 2px; }
.branch input { flex-shrink: 0; width: 16px; height: 16px; accent-color: var(--c-ink); cursor: pointer; }
.code { display: block; font-size: 12px; color: var(--c-text-2); }
.branch:hover { background: var(--c-surface-2); }
.branch.selected { background: var(--c-ink-bg); color: var(--c-ink); font-weight: 700; }
button { min-height: 34px; border: 0; background: transparent; color: inherit; cursor: pointer; }
.choice { flex: 1; min-width: 92px; padding: 6px 6px 6px 0; text-align: left; overflow-wrap: anywhere; }
.choice:first-child { margin-left: 26px; }
.toggle { width: 26px; flex-shrink: 0; color: var(--c-text-2); }
.toggle::before { content: ""; display: block; margin: auto; width: 6px; height: 6px; border: solid currentColor; border-width: 1.5px 1.5px 0 0; transform: rotate(45deg); }
.toggle[aria-expanded=true]::before { transform: rotate(135deg); }
</style>
