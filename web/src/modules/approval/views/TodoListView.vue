<script setup lang="ts">
import { computed } from "vue";
import { useQuery, useQueryClient } from "@tanstack/vue-query";
import { ElMessage, ElMessageBox } from "element-plus";
import { approveTask, listTodos } from "@/api/workbench";
import { errorMessage } from "@/api/problem";

const queryClient = useQueryClient();
const query = useQuery({ queryKey: ["approval", "todo"], queryFn: listTodos });
const tasks = computed(() => query.data.value?.items ?? []);

function formatDate(value: string | undefined): string {
  return value ? new Date(value).toLocaleString("zh-CN", { hour12: false }) : "—";
}

async function approve(taskId: string | undefined, version: number | undefined): Promise<void> {
  if (!taskId || version === undefined) return;
  try {
    const { value } = await ElMessageBox.prompt("请输入审批意见。", "审批通过", {
      inputType: "textarea",
      inputValidator: (value) => Boolean(value.trim()) || "请填写审批意见。",
      confirmButtonText: "通过",
      cancelButtonText: "取消",
    });
    await approveTask(taskId, version, value);
    await queryClient.invalidateQueries({ queryKey: ["approval", "todo"] });
    await queryClient.invalidateQueries({ queryKey: ["notify", "messages"] });
    ElMessage.success("审批已完成。");
  } catch (error) {
    if (error === "cancel" || error === "close") return;
    ElMessage.error(errorMessage(error));
  }
}
</script>

<template>
  <section>
    <header class="page-header">
      <div>
        <p class="eyebrow">
          APPROVAL · TODO
        </p>
        <h1 class="page-heading">
          我的待办
        </h1>
        <p class="page-note">
          显示分派给当前登录用户的审批任务。
        </p>
      </div>
      <span class="count">{{ query.data.value?.total ?? 0 }} 项</span>
    </header>

    <div class="panel table-panel">
      <el-table
        v-loading="query.isLoading.value"
        :data="tasks"
        size="small"
        row-key="id"
      >
        <el-table-column
          prop="docTitle"
          label="单据标题"
          min-width="220"
        />
        <el-table-column
          prop="nodeName"
          label="审批节点"
          width="180"
        />
        <el-table-column
          label="单据编号"
          min-width="240"
        >
          <template #default="scope">
            <span class="font-mono">{{ scope.row.docId }}</span>
          </template>
        </el-table-column>
        <el-table-column
          label="进入时间"
          width="190"
        >
          <template #default="scope">
            <span class="font-mono">{{ formatDate(scope.row.createdAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column
          label="操作"
          width="110"
          fixed="right"
        >
          <template #default="scope">
            <el-button
              link
              type="primary"
              @click="approve(scope.row.id, scope.row.version)"
            >
              审批
            </el-button>
          </template>
        </el-table-column>
      </el-table>
      <el-empty
        v-if="!query.isLoading.value && tasks.length === 0"
        description="当前没有待办"
      />
      <el-alert
        v-if="query.isError.value"
        title="待办读取失败"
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

.count {
  color: var(--c-text-2);
  font-family: var(--font-mono);
}

.table-panel {
  padding: 8px 14px 10px;
}
</style>
