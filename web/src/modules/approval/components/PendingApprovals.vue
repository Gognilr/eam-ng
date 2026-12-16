<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useRoute } from "vue-router";
import { useQuery, useQueryClient } from "@tanstack/vue-query";
import { ElMessage, ElMessageBox } from "element-plus";
import { ApiError, errorMessage } from "@/api/problem";
import {
  addSigners, approveTask, getInstance, listTodos, rejectTask,
  returnTask, transferTask, type ApprovalTask,
} from "@/api/approval";
import { formatDateTime } from "@/utils/date-time";
import { isCancel, isUuid } from "../input";
import { availableTaskActions, taskActionLabel, type TaskAction } from "../available-actions";
import SelectedTodo from "./SelectedTodo.vue";

const props = defineProps<{ active: boolean }>();
const emit = defineEmits<{ count: [value: number | undefined] }>();
const queryClient = useQueryClient();
const route = useRoute();
const targeted = computed(() => route.query.taskId !== undefined);
const acting = ref(false);
const todoQuery = useQuery({
  queryKey: ["approval", "todo"],
  queryFn: listTodos,
  refetchOnMount: "always",
  enabled: computed(() => props.active),
});
const ready = computed(() => todoQuery.isSuccess.value && !todoQuery.isPaused.value && !todoQuery.isFetching.value);
const tasks = computed<ApprovalTask[]>(() => ready.value ? todoQuery.data.value?.items ?? [] : []);
// 只在当前账号的实时待办中匹配任务，不向接口传入外部给定的 ID，也不回落到其他待办。
const selected = computed(() => {
  const id = route.query.taskId;
  return typeof id === "string" && id ? tasks.value.find((task) => task.id === id) : undefined;
});
watch(() => route.query.taskId, () => {
  if (route.name === "approval-todo" && props.active) void todoQuery.refetch();
});
watch(() => ready.value ? todoQuery.data.value?.total : undefined, (count) => emit("count", count), { immediate: true });

async function promptOpinion(title: string): Promise<string> {
  const result = await ElMessageBox.prompt("请输入办理意见。", title, {
    inputType: "textarea",
    inputValidator: (value) => Boolean(value.trim()) || "办理意见不能为空。",
    confirmButtonText: "确认",
    cancelButtonText: "取消",
  });
  return result.value;
}

async function handleTaskAction(task: ApprovalTask, action: TaskAction): Promise<void> {
  if (acting.value || !availableTaskActions(task).includes(action) || !task.id || task.version === undefined) return;
  acting.value = true;
  try {
    if (action === "APPROVE") {
      const opinion = await promptOpinion("审批通过");
      try {
        await approveTask(task.id, { version: task.version, opinion });
      } catch (error) {
        if (!(error instanceof ApiError) || error.problem?.code !== "APV-011") throw error;
        const { value: credential } = await ElMessageBox.prompt(
          "此审批节点要求再次验证当前账号口令。凭据不会写入审批意见。",
          "身份确认",
          {
            inputType: "password",
            inputValidator: (value) => Boolean(value) || "请输入当前账号口令。",
            confirmButtonText: "验证并通过",
            cancelButtonText: "取消",
          },
        );
        await approveTask(task.id, { version: task.version, opinion, credential });
      }
      ElMessage.success("审批已完成。");
    } else if (action === "REJECT") {
      const opinion = await promptOpinion("驳回审批");
      await rejectTask(task.id, { version: task.version, opinion });
      ElMessage.success("审批已驳回。");
    } else if (action === "RETURN") {
      const previousTargets = task.instanceId
        ? (await getInstance(task.instanceId)).history
            ?.filter((item) => item.action === "APPROVE" && item.nodeCode)
            .map((item) => item.nodeCode as string) ?? []
        : [];
      const targets = [...new Set(["APPLICANT", ...previousTargets])];
      const { value: targetNodeCode } = await ElMessageBox.prompt(
        `可选目标：${targets.join("、")}`,
        "退回审批",
        {
          inputPlaceholder: "填写目标节点编码，或 APPLICANT",
          inputValidator: (value) => targets.includes(value.trim()) || "请选择有效的退回目标。",
          confirmButtonText: "下一步",
          cancelButtonText: "取消",
        },
      );
      const opinion = await promptOpinion("退回意见");
      await returnTask(task.id, {
        version: task.version,
        targetNodeCode: targetNodeCode.trim(),
        opinion,
      });
      ElMessage.success("审批已退回。");
    } else if (action === "TRANSFER") {
      const { value: toUserId } = await ElMessageBox.prompt("填写接收人的用户编号。", "转办审批", {
        inputValidator: (value) => isUuid(value) || "请输入有效的用户编号。",
        confirmButtonText: "下一步",
        cancelButtonText: "取消",
      });
      const opinion = await promptOpinion("转办说明");
      await transferTask(task.id, { version: task.version, toUserId, opinion });
      ElMessage.success("审批任务已转办。");
    } else if (action === "ADD_SIGN") {
      const { value: idsText } = await ElMessageBox.prompt(
        "填写加签人员用户编号，多个编号用英文逗号分隔。",
        "审批加签",
        {
          inputValidator: (value) => {
            const ids = value.split(",").map((item) => item.trim()).filter(Boolean);
            return ids.length > 0 && ids.every(isUuid) || "请输入一个或多个有效的用户编号。";
          },
          confirmButtonText: "下一步",
          cancelButtonText: "取消",
        },
      );
      const { value: position } = await ElMessageBox.prompt("输入 BEFORE 或 AFTER。", "加签位置", {
        inputValue: "BEFORE",
        inputValidator: (value) => ["BEFORE", "AFTER"].includes(value.toUpperCase()) || "请输入 BEFORE 或 AFTER。",
        confirmButtonText: "下一步",
        cancelButtonText: "取消",
      });
      const opinion = await promptOpinion("加签说明");
      await addSigners(task.id, {
        version: task.version,
        userIds: idsText.split(",").map((item) => item.trim()).filter(Boolean),
        position: position.toUpperCase() as "BEFORE" | "AFTER",
        opinion,
      });
      ElMessage.success("已添加审批人。");
    }
    await refreshApprovalLists();
  } catch (error) {
    if (isCancel(error)) return;
    ElMessage.error(errorMessage(error));
    if (error instanceof ApiError && [403, 404, 409].includes(error.status)) await refreshApprovalLists();
  } finally {
    acting.value = false;
  }
}

async function refreshApprovalLists(): Promise<void> {
  await Promise.all([
    queryClient.invalidateQueries({ queryKey: ["approval", "todo"] }),
    queryClient.invalidateQueries({ queryKey: ["approval", "done"] }),
    queryClient.invalidateQueries({ queryKey: ["approval", "cc"] }),
    queryClient.invalidateQueries({ queryKey: ["approval", "delegations"] }),
    queryClient.invalidateQueries({ queryKey: ["notify", "messages"] }),
    queryClient.invalidateQueries({ queryKey: ["lifecycle", "todos"] }),
    queryClient.invalidateQueries({ queryKey: ["asset", "change"] }),
    queryClient.invalidateQueries({ queryKey: ["asset", "list", "change"] }),
  ]);
}
</script>

<template>
  <p
    v-if="todoQuery.isPaused.value"
    role="status"
  >
    网络已断开，待办尚未读取。
  </p>
  <p
    v-else-if="todoQuery.isFetching.value"
    role="status"
  >
    正在读取待办…
  </p>
  <el-alert
    v-else-if="todoQuery.isError.value"
    :title="'待办读取失败：' + errorMessage(todoQuery.error.value)"
    type="error"
    :closable="false"
  >
    <el-button
      text
      @click="todoQuery.refetch()"
    >
      重试
    </el-button>
  </el-alert>
  <SelectedTodo
    v-else-if="selected"
    :task="selected"
    :busy="acting"
    @action="selected && handleTaskAction(selected, $event)"
  />
  <p
    v-else-if="targeted"
    role="status"
  >
    该任务已处理或不在当前待办中。
  </p>
  <el-table
    v-else
    empty-text="当前没有待办"
    :data="tasks"
    size="small"
    row-key="id"
  >
    <el-table-column
      label="单据标题"
      min-width="210"
    >
      <template #default="{ row }">
        <router-link
          v-if="row.id"
          :to="{ name: 'approval-todo', query: { taskId: row.id } }"
        >
          {{ row.docTitle || row.docType || '审批待办' }}
        </router-link>
        <span v-else>{{ row.docTitle || '未提供标题' }}</span>
      </template>
    </el-table-column>
    <el-table-column
      prop="nodeName"
      label="审批节点"
      width="160"
    />
    <el-table-column
      label="单据编号"
      min-width="220"
    >
      <template #default="scope">
        <span class="font-mono">{{ scope.row.docId }}</span>
      </template>
    </el-table-column>
    <el-table-column
      label="进入时间"
      width="185"
    >
      <template #default="scope">
        {{ formatDateTime(scope.row.createdAt, "未提供") }}
      </template>
    </el-table-column>
    <el-table-column
      label="办理时限"
      width="185"
    >
      <template #default="scope">
        {{ formatDateTime(scope.row.dueAt, "未设置期限") }}
      </template>
    </el-table-column>
    <el-table-column
      label="委托来源"
      width="170"
    >
      <template #default="scope">
        {{ scope.row.delegatedFromUserName || "—" }}
      </template>
    </el-table-column>
    <el-table-column
      label="操作"
      width="300"
      fixed="right"
    >
      <template #default="scope">
        <el-button
          v-for="action in availableTaskActions(scope.row)"
          :key="action"
          link
          :type="action === 'APPROVE' ? 'primary' : action === 'REJECT' ? 'danger' : 'default'"
          :disabled="acting"
          @click="handleTaskAction(scope.row, action)"
        >
          {{ taskActionLabel(action) }}
        </el-button>
      </template>
    </el-table-column>
  </el-table>
</template>
