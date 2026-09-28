<script setup lang="ts">
import { computed, ref } from "vue";
import { useQuery } from "@tanstack/vue-query";
import { listMessages } from "@/api/workbench";

const page = ref(1);
const query = useQuery({
  queryKey: computed(() => ["notify", "messages", page.value]),
  queryFn: () => listMessages(page.value),
});
const messages = computed(() => query.data.value?.items ?? []);

function formatDate(value: string | undefined): string {
  return value ? new Date(value).toLocaleString("zh-CN", { hour12: false }) : "—";
}
</script>

<template>
  <section>
    <header class="page-header">
      <div>
        <p class="eyebrow">
          NOTIFY · INBOX
        </p>
        <h1 class="page-heading">
          消息
        </h1>
        <p class="page-note">
          站内通知会随 SSE 推送刷新。
        </p>
      </div>
      <span class="count">共 {{ query.data.value?.total ?? 0 }} 条</span>
    </header>

    <div class="panel table-panel">
      <el-table
        v-loading="query.isLoading.value"
        :data="messages"
        size="small"
        row-key="id"
      >
        <el-table-column
          label="类别"
          width="120"
        >
          <template #default="scope">
            <span class="status-text">{{ scope.row.category }}</span>
          </template>
        </el-table-column>
        <el-table-column
          prop="title"
          label="标题"
          min-width="200"
        />
        <el-table-column
          prop="body"
          label="内容"
          min-width="280"
        />
        <el-table-column
          label="关联单据"
          min-width="200"
        >
          <template #default="scope">
            <span class="font-mono">{{ scope.row.docId || "—" }}</span>
          </template>
        </el-table-column>
        <el-table-column
          label="时间"
          width="190"
        >
          <template #default="scope">
            <span class="font-mono">{{ formatDate(scope.row.createdAt) }}</span>
          </template>
        </el-table-column>
      </el-table>
      <div class="table-footer">
        <el-pagination
          v-model:current-page="page"
          :page-size="query.data.value?.size ?? 20"
          :total="query.data.value?.total ?? 0"
          layout="prev, pager, next"
          small
        />
      </div>
      <el-empty
        v-if="!query.isLoading.value && messages.length === 0"
        description="暂无消息"
      />
      <el-alert
        v-if="query.isError.value"
        title="消息读取失败"
        type="error"
        :closable="false"
      />
    </div>
  </section>
</template>

<style scoped>
.page-header {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  margin-bottom: 20px;
}

.eyebrow {
  margin: 0 0 7px;
  color: var(--c-text-2);
  font-family: var(--font-mono);
  font-size: 11px;
}

.count,
.status-text {
  color: var(--c-text-2);
}

.count {
  font-family: var(--font-mono);
}

.table-panel {
  padding: 8px 14px 2px;
}

.table-footer {
  display: flex;
  min-height: 50px;
  align-items: center;
  justify-content: flex-end;
}
</style>
