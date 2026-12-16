<script setup lang="ts">
import { computed } from "vue";
import { useQuery } from "@tanstack/vue-query";
import { listCc, listDone } from "@/api/approval";
import { errorMessage } from "@/api/problem";
import { formatDateTime } from "@/utils/date-time";

const props = defineProps<{ kind: "done" | "cc"; active: boolean }>();
const records = useQuery({
  queryKey: computed(() => ["approval", props.kind] as const),
  queryFn: async ({ queryKey: [, kind] }) => kind === "done" ? await listDone() : await listCc(),
  enabled: computed(() => props.active),
});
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
  </el-table>
</template>
