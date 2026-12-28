<script setup lang="ts">
import { computed } from "vue";
import { useRouter, useRoute } from "vue-router";
import { localRegisteredRoute } from "@/app/router";
import type { AssetListKind } from "@/api/asset";
import { assetLists } from "../presentation";

const props = defineProps<{ kind: AssetListKind }>();
const router = useRouter();
const route = useRoute();
const sources = new Map([
  ["asset-quality", "完整度报表"], ["workbench", "工作台"], ["search", "检索结果"], ["approval-todo", "我的审批"],
  ["asset-equipment-list", "设备台账"], ["asset-change-list", "变动申请"],
  ["asset-equipment-detail", "设备档案"], ["asset-change-detail", "申请详情"],
]);
const origin = computed(() => {
  const back = router.options.history.state.back;
  if (typeof back !== "string" || back === route.fullPath || !localRegisteredRoute(back)) return;
  return sources.get(String(router.resolve(back).name));
});
function goBack(): void {
  if (origin.value) router.back();
  else void router.replace(assetLists[props.kind].path);
}
</script>

<template>
  <button
    type="button"
    data-return
    @click="goBack"
  >
    返回{{ origin ?? assetLists[kind].title }}
  </button>
</template>

<style scoped>
button { background: transparent; border: 1px solid var(--c-line-strong); border-radius: 3px; padding: 7px 12px; color: var(--c-text); cursor: pointer; }
</style>
