<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from "vue";
import { onlineManager, useQuery } from "@tanstack/vue-query";
import { getModuleStates } from "@/api/module-states";
import { useAuthStore } from "@/app/stores/auth";
import { formatDateTime } from "@/utils/date-time";

const auth = useAuthStore();
const actor = computed(() => auth.can("ops:module:view") ? auth.user?.id : undefined);
const online = ref(onlineManager.isOnline() && navigator.onLine);
const unsubscribe = onlineManager.subscribe((value) => { online.value = value; });
onBeforeUnmount(unsubscribe);
const query = useQuery({
  queryKey: computed(() => ["ops", "module-states", actor.value] as const),
  queryFn: ({ queryKey: [, , owner], signal }) => {
    if (!owner) throw new Error("没有模块状态查看权限。");
    return getModuleStates(signal);
  },
  enabled: computed(() => !!actor.value && online.value),
  staleTime: 0,
  gcTime: 0,
  refetchOnMount: "always",
});
const records = computed(() => actor.value && online.value && query.isSuccess.value
  && !query.isPaused.value && !query.isFetching.value ? query.data.value : undefined);
</script>

<template>
  <section
    v-if="actor"
    aria-labelledby="module-state-heading"
  >
    <h2 id="module-state-heading">
      模块配置状态
    </h2>
    <p>以下是开关配置，不代表服务健康或账号可以办理业务。</p>
    <p
      v-if="!online || query.isPaused.value"
      role="status"
    >
      网络已断开，模块状态未能确认。
    </p>
    <p
      v-else-if="query.isFetching.value || query.isPending.value"
      role="status"
    >
      正在读取模块状态…
    </p>
    <p
      v-else-if="query.isError.value"
      role="alert"
    >
      模块状态未能确认。
    </p>
    <el-table
      v-else-if="records?.length"
      :data="records"
      row-key="code"
      size="small"
    >
      <el-table-column
        label="模块"
        prop="name"
      />
      <el-table-column
        label="编码"
        prop="code"
      />
      <el-table-column label="上级模块编码">
        <template #default="{ row }">
          {{ row.parentCode ?? "—" }}
        </template>
      </el-table-column>
      <el-table-column label="开关状态">
        <template #default="{ row }">
          <el-tag :type="row.enabled ? 'success' : 'info'">
            {{ row.enabled ? "已启用" : "已停用" }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column label="模块性质">
        <template #default="{ row }">
          {{ row.toggleable ? "可配置开关" : "固定模块" }}
        </template>
      </el-table-column>
      <el-table-column label="最近变更（北京时间）">
        <template #default="{ row }">
          {{ formatDateTime(row.changedAt, "未提供") }}
        </template>
      </el-table-column>
    </el-table>
    <p
      v-else-if="records"
      role="status"
    >
      没有可查看的模块状态。
    </p>
    <el-button
      v-if="online && !query.isFetching.value && !query.isPending.value"
      text
      @click="query.refetch()"
    >
      {{ query.isError.value ? "重试读取" : "刷新模块状态" }}
    </el-button>
  </section>
</template>
