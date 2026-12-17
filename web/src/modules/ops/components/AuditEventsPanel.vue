<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from "vue";
import { onlineManager, useQuery } from "@tanstack/vue-query";
import { getAuditEvents, auditEventPageSize } from "@/api/audit-events";
import { useAuthStore } from "@/app/stores/auth";
import PageList from "@/components/PageList/PageList.vue";
import { formatDateTime } from "@/utils/date-time";

const auth = useAuthStore();
const actor = computed(() => auth.can("sys:audit:view") ? auth.user?.id : undefined);
const online = ref(onlineManager.isOnline() && navigator.onLine);
const stopOnline = onlineManager.subscribe((value) => { online.value = value; });
onBeforeUnmount(stopOnline);
const page = ref(1);
const query = useQuery({
  queryKey: computed(() => ["ops", "audit-events", actor.value, page.value] as const),
  queryFn: ({ queryKey: [, , currentActor, requested], signal }) => {
    if (!currentActor) throw new Error("未授权查看审计事件。");
    return getAuditEvents(requested, signal);
  },
  enabled: computed(() => !!actor.value && online.value),
  staleTime: 0,
  gcTime: 0,
  refetchOnMount: "always",
});
const result = computed(() => actor.value && online.value && query.isSuccess.value && !query.isPaused.value
  && !query.isFetching.value && query.data.value?.page === page.value ? query.data.value : undefined);
const labels: Record<string, string> = {
  PERMISSION: "权限", CONFIG: "配置", BUSINESS: "业务", PII_VIEW: "敏感信息查看",
  EXPORT: "导出", INTEGRATION: "集成", SYSTEM: "系统", SECURITY: "安全", OPERATION: "运维操作",
};
</script>

<template>
  <PageList
    v-if="actor"
    title="审计事件"
    heading-level="h2"
    :page="page"
    :page-size="auditEventPageSize"
    :total="result?.total ?? 0"
    @page-change="page = $event"
  >
    <p
      v-if="!online || query.isPaused.value"
      role="status"
    >
      网络已断开，尚未核对当前审计事件。
    </p>
    <p
      v-else-if="query.isFetching.value || query.isPending.value"
      role="status"
    >
      正在读取审计事件…
    </p>
    <div
      v-else-if="query.isError.value"
      role="alert"
    >
      <p>审计事件不可读取，当前结果未确认。</p>
      <el-button
        text
        @click="query.refetch()"
      >
        重试读取
      </el-button>
    </div>
    <template v-else-if="result">
      <el-table
        v-if="result.items.length"
        :data="result.items"
        size="small"
      >
        <el-table-column label="时间（北京时间）">
          <template #default="{ row }">
            {{ formatDateTime(row.at, "未提供") }}
          </template>
        </el-table-column>
        <el-table-column label="类别">
          <template #default="{ row }">
            {{ labels[row.category] ?? "未提供" }}
          </template>
        </el-table-column>
        <el-table-column label="模块">
          <template #default="{ row }">
            {{ row.moduleCode || "未提供" }}
          </template>
        </el-table-column>
        <el-table-column label="动作编码">
          <template #default="{ row }">
            {{ row.action || "未提供" }}
          </template>
        </el-table-column>
      </el-table>
      <p
        v-else
        role="status"
      >
        {{ page === 1 ? "没有可查看的审计事件。" : "本页已无可查看的事件。" }}
        <el-button
          v-if="page > 1"
          text
          @click="page = 1"
        >
          返回第一页
        </el-button>
      </p>
    </template>
  </PageList>
</template>
