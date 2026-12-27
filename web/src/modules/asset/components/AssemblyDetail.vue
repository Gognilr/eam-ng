<script setup lang="ts">
import { computed } from "vue";
import { useQuery } from "@tanstack/vue-query";
import type { components } from "@/api/generated/schema";
import { getLedgerNode, getPositionGroup } from "@/api/asset";
import { ledgerChildren } from "../use-ledger-children";
import { isAssetId } from "../use-ledger-filters";

type Location = components["schemas"]["LocationRef"];
const props = defineProps<{ node: Location }>();
defineEmits<{ locate: [id: string] }>();

// B01 §3.1、T08。主备组属于当前位号，父子关系只取附属位号的记录。
const relations = new Map([["DRIVER", "驱动机"], ["AUXILIARY", "辅机"], ["ATTACHED", "附属"]]);
const main = computed(() => props.node.nodeType === "TAG");
const groupId = computed(() => props.node.positionGroupId);
const group = useQuery({
  queryKey: computed(() => ["asset", "position-group", props.node.id, groupId.value] as const),
  enabled: computed(() => isAssetId(groupId.value)),
  queryFn: async ({ queryKey: [, , , id], signal }) => {
    if (!isAssetId(id)) throw new Error("请重新选择位号。");
    const row = await getPositionGroup(id, signal);
    if (row.id !== id || !row.name?.trim()
      || (row.unitId != null && (!isAssetId(row.unitId) || row.unitId !== props.node.unitId))) {
      throw new Error("未能核对主备组。");
    }
    return row;
  },
  staleTime: 0,
  gcTime: 0,
});
const verified = computed(() => group.isSuccess.value && !group.isFetching.value && !group.isPaused.value
  && group.data.value?.id === groupId.value ? group.data.value : undefined);

const children = useQuery(computed(() => ({
  ...ledgerChildren("location", props.node.id),
  enabled: main.value && isAssetId(props.node.id),
})));
const parent = useQuery({
  queryKey: computed(() => ["asset", "assembly-parent", props.node.id, props.node.parentId] as const),
  enabled: computed(() => !main.value && isAssetId(props.node.parentId) && props.node.parentId !== props.node.id),
  queryFn: async ({ queryKey: [, , , id], signal }) => {
    if (!isAssetId(id)) throw new Error("请重新选择位号。");
    const row = await getLedgerNode("location", id, signal);
    if (row.id !== id || !("nodeType" in row) || row.nodeType !== "TAG") {
      throw new Error("未能核对上级位号。");
    }
    return row;
  },
  staleTime: 0,
  gcTime: 0,
});
const linked = computed(() => main.value ? children : parent);
const related = computed<Location[] | undefined>(() => {
  if (!linked.value.isSuccess.value || linked.value.isFetching.value || linked.value.isPaused.value) return;
  if (!main.value) {
    const row = parent.data.value;
    return row && row.id === props.node.parentId ? [row] : undefined;
  }
  return children.data.value?.filter((row) => "nodeType" in row && row.nodeType === "SUB_TAG");
});
function relation(node: Location) {
  return relations.get(node.relationType ?? "") ?? "关系待核对";
}
</script>

<template>
  <section
    class="assembly"
    data-page-code="asset.assembly.detail"
    aria-label="机组核对"
  >
    <h3>机组核对</h3>
    <button
      v-if="node.id"
      type="button"
      :data-locate="node.id"
      @click="$emit('locate', node.id)"
    >
      {{ main ? "主位号" : relation(node) }} · <span class="font-mono">{{ node.tagNo }}</span>
      {{ node.status === "DISABLED" ? "（停用）" : "" }} 查当前安装
    </button>
    <p v-if="groupId == null">
      主备组 · 未分组
    </p>
    <p v-else-if="group.isFetching.value">
      正在核对主备组…
    </p>
    <p v-else-if="verified">
      主备组 · {{ verified.name }}
      <span class="font-mono">{{ verified.code }}</span>
      <span v-if="verified.maxParallelMaint && verified.maxParallelMaint > 0">
        最多同时检修 {{ verified.maxParallelMaint }} 台
      </span>
    </p>
    <p v-else>
      主备组暂不可用
    </p>
    <h4>{{ main ? "附属位号" : "上级位号" }} · 查当前安装</h4>
    <p v-if="linked.isFetching.value">
      正在核对位号…
    </p>
    <p v-else-if="!related">
      {{ main ? "附属位号" : "上级位号" }}暂不可用
    </p>
    <p v-else-if="!related.length">
      暂无可查看的附属位号
    </p>
    <template v-else>
      <button
        v-for="row in related"
        :key="row.id"
        type="button"
        :data-locate="row.id"
        @click="row.id && $emit('locate', row.id)"
      >
        <span v-if="main">{{ relation(row) }} · </span>
        <span class="font-mono">{{ row.tagNo }}</span>
        {{ row.name }}{{ row.status === "DISABLED" ? "（停用）" : "" }}
      </button>
    </template>
  </section>
</template>

<style scoped>
.assembly { padding: 10px 12px; border-bottom: 1px solid var(--c-line); line-height: 1.6; }
h3, h4, p { margin: 0; font-size: inherit; }
h4 { font-weight: 500; border-top: 1px solid var(--c-line); padding-top: 6px; margin-top: 8px; }
p { color: var(--c-text-2); }
p span:last-child:not(.font-mono) { display: block; }
button { display: block; width: 100%; min-height: 34px; padding: 4px 0; border: 0; text-align: left;
  color: var(--c-ink); background: transparent; font: inherit; cursor: pointer; overflow-wrap: anywhere; }
button:hover, button:focus-visible { text-decoration: underline; }
</style>
