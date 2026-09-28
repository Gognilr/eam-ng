<script setup lang="ts">
import { computed, ref } from "vue";
import { useQuery } from "@tanstack/vue-query";
import { useRouter } from "vue-router";
import { listDemoRequests } from "@/api/demo";

const page = ref(1);
const router = useRouter();
const query = useQuery({
  queryKey: computed(() => ["demo", "requests", page.value]),
  queryFn: () => listDemoRequests(page.value),
});
const rows = computed(() => query.data.value?.items ?? []);

function formatDate(value: string | undefined): string {
  return value ? new Date(value).toLocaleString("zh-CN", { hour12: false }) : "—";
}

function openRequest(id: string | undefined): void {
  if (id) void router.push({ name: "demo-request-detail", params: { id } });
}
</script>

<template>
  <section>
    <header class="page-header">
      <div>
        <p class="eyebrow">
          DEMO · WP-1.0
        </p>
        <h1 class="page-heading">
          示例单据
        </h1>
        <p class="page-note">
          用于验证登录、数据范围、流程和附件链路。
        </p>
      </div>
      <router-link
        v-auth="'demo:request:create'"
        to="/demo/requests/new"
        class="link-button"
      >
        新建单据
      </router-link>
    </header>

    <div class="panel table-panel">
      <el-table
        v-loading="query.isLoading.value"
        :data="rows"
        row-key="id"
        size="small"
      >
        <el-table-column
          label="单据编号"
          min-width="250"
        >
          <template #default="scope">
            <button
              class="record-link font-mono"
              @click="openRequest(scope.row.id)"
            >
              {{ scope.row.id }}
            </button>
          </template>
        </el-table-column>
        <el-table-column
          prop="title"
          label="标题"
          min-width="180"
        />
        <el-table-column
          prop="status"
          label="状态"
          width="180"
        >
          <template #default="scope">
            <span class="status-text">{{ scope.row.status }}</span>
          </template>
        </el-table-column>
        <el-table-column
          label="创建时间"
          width="190"
        >
          <template #default="scope">
            <span class="font-mono">{{ formatDate(scope.row.createdAt) }}</span>
          </template>
        </el-table-column>
      </el-table>
      <div class="table-footer">
        <span class="total">共 {{ query.data.value?.total ?? 0 }} 条</span>
        <el-pagination
          v-model:current-page="page"
          :page-size="query.data.value?.size ?? 20"
          :total="query.data.value?.total ?? 0"
          layout="prev, pager, next"
          small
        />
      </div>
      <el-alert
        v-if="query.isError.value"
        title="列表读取失败"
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
  gap: 20px;
  margin-bottom: 20px;
}

.eyebrow {
  margin: 0 0 7px;
  color: var(--c-text-2);
  font-family: var(--font-mono);
  font-size: 11px;
}

.link-button {
  display: inline-flex;
  min-height: 34px;
  align-items: center;
  padding: 0 14px;
  border: 1px solid var(--c-ink);
  border-radius: 3px;
  background: var(--c-ink);
  color: #fff;
  text-decoration: none;
}

.table-panel {
  padding: 8px 14px 2px;
}

.record-link {
  padding: 0;
  border: 0;
  background: transparent;
  color: var(--c-ink);
  cursor: pointer;
  text-decoration: underline;
  text-underline-offset: 2px;
}

.status-text {
  color: var(--c-text-2);
}

.table-footer {
  display: flex;
  min-height: 50px;
  align-items: center;
  justify-content: space-between;
  color: var(--c-text-2);
  font-size: 12px;
}

@media (max-width: 620px) {
  .page-header {
    align-items: flex-start;
    flex-direction: column;
  }
}
</style>
