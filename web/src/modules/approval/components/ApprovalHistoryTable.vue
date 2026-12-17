<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useQuery } from "@tanstack/vue-query";
import { listCc, listDone, type ApprovalCc, type ApprovalTask } from "@/api/approval";
import { errorMessage } from "@/api/problem";
import { formatDateTime } from "@/utils/date-time";
import { useAuthStore } from "@/app/stores/auth";
import { isUuid } from "../input";
import ApprovalInstanceHistory from "./ApprovalInstanceHistory.vue";

const auth = useAuthStore();
const props = defineProps<{ kind: "done" | "cc"; active: boolean }>();
const records = useQuery({
  queryKey: computed(() => ["approval", props.kind] as const),
  queryFn: async ({ queryKey: [, kind] }) => kind === "done" ? await listDone() : await listCc(),
  enabled: computed(() => props.active),
});
type Selection = { instanceId: string; docId: string; docType: string };
const selected = ref<Selection>();
function selectionFor(row: ApprovalTask | ApprovalCc): Selection | undefined {
  const { instanceId, docId, docType } = row;
  return instanceId && isUuid(instanceId) && docId && isUuid(docId) && docType
    ? { instanceId, docId, docType } : undefined;
}
function open(row: ApprovalTask | ApprovalCc): void {
  if (!props.active || !records.isSuccess.value || records.isFetching.value || records.isPaused.value) return;
  selected.value = selectionFor(row);
}
watch([() => props.active, () => auth.user, records.isError, records.isPaused], () => {
  selected.value = undefined;
}, { flush: "sync", deep: true });
</script>

<template>
  <p
    v-if="records.isPaused.value"
    role="status"
  >
    网络已断开，记录尚未读取。
  </p>
  <p
    v-else-if="records.isFetching.value"
    role="status"
  >
    正在读取…
  </p>
  <div
    v-else-if="records.isError.value"
    role="alert"
    class="tool-error"
  >
    {{ errorMessage(records.error.value) }}
    <el-button
      text
      @click="records.refetch()"
    >
      重试
    </el-button>
  </div>
  <el-table
    v-else
    :data="records.data.value?.items ?? []"
    :empty-text="kind === 'done' ? '暂无已办' : '暂无抄送'"
    size="small"
    row-key="id"
  >
    <el-table-column
      prop="docTitle"
      label="单据标题"
      min-width="220"
    />
    <el-table-column
      v-if="kind === 'done'"
      prop="nodeName"
      label="审批节点"
      width="160"
    />
    <el-table-column
      label="单据编号"
      min-width="240"
    >
      <template #default="{ row }">
        <span class="font-mono">{{ row.docId }}</span>
      </template>
    </el-table-column>
    <el-table-column
      :label="kind === 'done' ? '办理时间' : '抄送时间'"
      width="190"
    >
      <template #default="{ row }">
        {{ formatDateTime(kind === 'done' ? row.doneAt : row.createdAt, '—') }}
      </template>
    </el-table-column>
    <el-table-column
      v-if="kind === 'cc'"
      label="已读时间"
      width="190"
    >
      <template #default="{ row }">
        {{ formatDateTime(row.readAt, '—') }}
      </template>
    </el-table-column>
    <el-table-column
      label="操作"
      width="133"
      fixed="right"
    >
      <template #default="{ row }">
        <el-button
          v-if="selectionFor(row)"
          link
          @click="open(row)"
        >
          查看审批经过
        </el-button>
      </template>
    </el-table-column>
  </el-table>
  <ApprovalInstanceHistory
    v-if="selected"
    :selection="selected"
    @close="selected = undefined"
  />
</template>
