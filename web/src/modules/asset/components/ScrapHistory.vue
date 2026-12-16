<script setup lang="ts">
import { computed, ref } from "vue";
import { useQuery } from "@tanstack/vue-query";
import { getChangeApprovals, getChangeStateLogs } from "@/api/asset";
import { ApiError } from "@/api/problem";
import { formatDateTime } from "@/utils/date-time";
import { changeStates, describeCode } from "../presentation";
import AssetReadState from "./AssetReadState.vue";

const props = defineProps<{ id: string }>();
const expanded = ref(false);
const logs = useQuery({
  queryKey: computed(() => ["asset", "change", props.id, "states"] as const),
  queryFn: async ({ queryKey: [, , id] }) => {
    const items = await getChangeStateLogs(id);
    if (items.some((item) => item.docType !== "EQUIP_CHANGE" || item.docId !== id)) {
      throw new Error("状态记录与当前申请不匹配，请重新读取。");
    }
    return items;
  },
  enabled: expanded,
  staleTime: 0,
});
const approvals = useQuery({
  queryKey: computed(() => ["asset", "change", props.id, "approvals"] as const),
  queryFn: ({ queryKey: [, , id] }) => getChangeApprovals(id),
  enabled: expanded,
  staleTime: 0,
});
const approvalActions = new Map([
  ["SUBMIT", "发起审批"], ["APPROVE", "通过"], ["REJECT", "驳回"], ["RETURN", "退回"],
  ["TRANSFER", "转办"], ["ADD_SIGN", "加签"], ["WITHDRAW", "撤回"],
]);
</script>

<template>
  <section class="history">
    <button
      type="button"
      data-change-history
      :aria-expanded="expanded"
      @click="expanded = !expanded"
    >
      {{ expanded ? '收起' : '查看' }}状态与审批记录
    </button>
    <template v-if="expanded">
      <h3>申请状态记录</h3>
      <AssetReadState
        allowed
        :loading="logs.isFetching.value"
        :paused="logs.isPaused.value"
        :error="logs.error.value"
        @retry="logs.refetch()"
      >
        <ol v-if="logs.data.value?.length">
          <li
            v-for="(item, index) in logs.data.value"
            :key="index"
          >
            <span class="font-mono">{{ formatDateTime(item.occurredAt) }}</span>
            <strong>{{ describeCode(changeStates, item.fromState) }} → {{ describeCode(changeStates, item.toState) }}</strong>
            <span>{{ item.operatorName || (item.auto ? '系统处理' : '经办人未提供') }}</span>
            <p v-if="item.comment">
              {{ item.comment }}
            </p>
          </li>
        </ol>
        <p v-else>
          暂无状态记录，办理后可刷新核对。
        </p>
      </AssetReadState>

      <h3>审批记录</h3>
      <p v-if="approvals.error.value instanceof ApiError && approvals.error.value.status === 404">
        暂无可查看的审批记录。尚未发起审批或不在可见范围内。
      </p>
      <AssetReadState
        v-else
        allowed
        :loading="approvals.isFetching.value"
        :paused="approvals.isPaused.value"
        :error="approvals.error.value"
        @retry="approvals.refetch()"
      >
        <ol v-if="approvals.data.value?.length">
          <li
            v-for="item in approvals.data.value"
            :key="item.id"
          >
            <span class="font-mono">{{ formatDateTime(item.occurredAt) }}</span>
            <strong>{{ item.nodeCode }} {{ describeCode(approvalActions, item.action) }}</strong>
            <span>{{ item.operatorName || '经办人未提供' }}</span>
            <p v-if="item.opinion">
              {{ item.opinion }}
            </p>
          </li>
        </ol>
        <p v-else>
          暂无可查看的审批记录，办理后可刷新核对。
        </p>
      </AssetReadState>
    </template>
  </section>
</template>

<style scoped>
.history { margin-top: 16px; padding-top: 14px; border-top: 1px solid var(--c-line); }
button { color: var(--c-ink); background: transparent; border: none; padding: 4px 0; cursor: pointer; }
h3 { margin: 16px 0 6px; font-size: 15px; }
ol { list-style: none; margin: 0; padding: 0; }
li { display: flex; flex-wrap: wrap; gap: 6px 20px; padding-block: 10px; overflow-wrap: anywhere; }
li + li { border-top: 1px solid var(--c-line); }
p { margin: 0; white-space: pre-wrap; flex-basis: 100%; }
</style>
