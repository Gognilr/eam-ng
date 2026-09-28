<script setup lang="ts">
import { computed, reactive, ref } from "vue";
import { useQuery, useQueryClient } from "@tanstack/vue-query";
import { ElMessage, ElMessageBox } from "element-plus";
import { ApiError, errorMessage } from "@/api/problem";
import {
  addSigners,
  approveTask,
  createDelegation,
  getInstance,
  listCc,
  listDelegations,
  listDone,
  listTodos,
  rejectTask,
  returnTask,
  transferTask,
  updateDelegation,
  type ApprovalDelegation,
  type ApprovalTask,
} from "@/api/approval";
import { availableTaskActions, taskActionLabel, type TaskAction } from "../available-actions";

type WorkbenchTab = "todo" | "done" | "cc" | "delegations";

const queryClient = useQueryClient();
const activeTab = ref<WorkbenchTab>("todo");
const delegationDialogVisible = ref(false);
const editingDelegation = ref<ApprovalDelegation>();
const delegationSaving = ref(false);
const delegationForm = reactive({
  toUserId: "",
  docTypes: "",
  startAt: new Date(Date.now() + 60_000),
  endAt: new Date(Date.now() + 86_400_000),
  reason: "",
});

const todoQuery = useQuery({
  queryKey: ["approval", "todo"],
  queryFn: listTodos,
  enabled: computed(() => activeTab.value === "todo"),
});
const doneQuery = useQuery({
  queryKey: ["approval", "done"],
  queryFn: listDone,
  enabled: computed(() => activeTab.value === "done"),
});
const ccQuery = useQuery({
  queryKey: ["approval", "cc"],
  queryFn: listCc,
  enabled: computed(() => activeTab.value === "cc"),
});
const delegationQuery = useQuery({
  queryKey: ["approval", "delegations"],
  queryFn: listDelegations,
  enabled: computed(() => activeTab.value === "delegations"),
});
const tasks = computed<ApprovalTask[]>(() => todoQuery.data.value?.items ?? []);

function formatDate(value: string | undefined): string {
  return value ? new Date(value).toLocaleString("zh-CN", { hour12: false }) : "—";
}

function isCancel(error: unknown): boolean {
  return error === "cancel" || error === "close";
}

function isUuid(value: string): boolean {
  return /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(value);
}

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
  if (!availableTaskActions(task).includes(action) || !task.id || task.version === undefined) return;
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
  }
}

async function refreshApprovalLists(): Promise<void> {
  await Promise.all([
    queryClient.invalidateQueries({ queryKey: ["approval", "todo"] }),
    queryClient.invalidateQueries({ queryKey: ["approval", "done"] }),
    queryClient.invalidateQueries({ queryKey: ["approval", "cc"] }),
    queryClient.invalidateQueries({ queryKey: ["approval", "delegations"] }),
    queryClient.invalidateQueries({ queryKey: ["notify", "messages"] }),
  ]);
}

function openNewDelegation(): void {
  editingDelegation.value = undefined;
  Object.assign(delegationForm, {
    toUserId: "",
    docTypes: "",
    startAt: new Date(Date.now() + 60_000),
    endAt: new Date(Date.now() + 86_400_000),
    reason: "",
  });
  delegationDialogVisible.value = true;
}

function openEditDelegation(delegation: ApprovalDelegation): void {
  editingDelegation.value = delegation;
  Object.assign(delegationForm, {
    toUserId: delegation.toUserId ?? "",
    docTypes: delegation.docTypes?.join(", ") ?? "",
    startAt: delegation.startAt ? new Date(delegation.startAt) : new Date(),
    endAt: delegation.endAt ? new Date(delegation.endAt) : new Date(Date.now() + 86_400_000),
    reason: delegation.reason ?? "",
  });
  delegationDialogVisible.value = true;
}

async function saveDelegation(): Promise<void> {
  if (delegationSaving.value) return;
  if (!isUuid(delegationForm.toUserId)) {
    ElMessage.error("请输入有效的被委托人用户编号。");
    return;
  }
  if (!(delegationForm.startAt instanceof Date) || !(delegationForm.endAt instanceof Date)
    || delegationForm.startAt >= delegationForm.endAt) {
    ElMessage.error("委托开始时间必须早于结束时间。");
    return;
  }
  if (!delegationForm.reason.trim()) {
    ElMessage.error("请填写委托原因。");
    return;
  }
  delegationSaving.value = true;
  try {
    const docTypes = delegationForm.docTypes.split(",").map((item) => item.trim()).filter(Boolean);
    const body = {
      toUserId: delegationForm.toUserId,
      docTypes: docTypes.length > 0 ? docTypes : undefined,
      startAt: delegationForm.startAt.toISOString(),
      endAt: delegationForm.endAt.toISOString(),
      reason: delegationForm.reason.trim(),
    };
    if (editingDelegation.value?.id) {
      if (editingDelegation.value.version === undefined) {
        throw new Error("委托版本缺失，无法安全更新。");
      }
      await updateDelegation(editingDelegation.value.id, {
        version: editingDelegation.value.version,
        cancelled: false,
        ...body,
      });
    } else {
      await createDelegation(body);
    }
    delegationDialogVisible.value = false;
    await queryClient.invalidateQueries({ queryKey: ["approval", "delegations"] });
    ElMessage.success("审批委托已保存。");
  } catch (error) {
    ElMessage.error(errorMessage(error));
  } finally {
    delegationSaving.value = false;
  }
}

async function cancelDelegation(delegation: ApprovalDelegation): Promise<void> {
  if (!delegation.id || delegation.version === undefined) return;
  try {
    await ElMessageBox.confirm("确认取消这条审批委托？", "取消委托", {
      confirmButtonText: "取消委托",
      cancelButtonText: "返回",
      type: "warning",
    });
    await updateDelegation(delegation.id, { version: delegation.version, cancelled: true });
    await queryClient.invalidateQueries({ queryKey: ["approval", "delegations"] });
    ElMessage.success("审批委托已取消。");
  } catch (error) {
    if (isCancel(error)) return;
    ElMessage.error(errorMessage(error));
  }
}
</script>

<template>
  <section>
    <header class="page-header">
      <div>
        <p class="eyebrow">
          APPROVAL · WORKBENCH
        </p>
        <h1 class="page-heading">
          我的审批
        </h1>
        <p class="page-note">
          待办操作按钮按服务端返回的 availableActions 展示。
        </p>
      </div>
      <span
        v-if="activeTab === 'todo'"
        class="count"
      >{{ todoQuery.data.value?.total ?? 0 }} 项待办</span>
    </header>

    <el-tabs
      v-model="activeTab"
      class="panel table-panel"
    >
      <el-tab-pane
        label="我的待办"
        name="todo"
      >
        <el-table
          v-loading="todoQuery.isLoading.value"
          :data="tasks"
          size="small"
          row-key="id"
        >
          <el-table-column
            prop="docTitle"
            label="单据标题"
            min-width="210"
          />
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
              {{ formatDate(scope.row.createdAt) }}
            </template>
          </el-table-column>
          <el-table-column
            label="办理时限"
            width="185"
          >
            <template #default="scope">
              {{ formatDate(scope.row.dueAt) }}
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
                @click="handleTaskAction(scope.row, action)"
              >
                {{ taskActionLabel(action) }}
              </el-button>
            </template>
          </el-table-column>
        </el-table>
        <el-empty
          v-if="!todoQuery.isLoading.value && tasks.length === 0"
          description="当前没有待办"
        />
        <el-alert
          v-if="todoQuery.isError.value"
          title="待办读取失败"
          type="error"
          :closable="false"
        />
      </el-tab-pane>

      <el-tab-pane
        label="我的已办"
        name="done"
      >
        <el-table
          v-loading="doneQuery.isLoading.value"
          :data="doneQuery.data.value?.items ?? []"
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
            width="160"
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
            label="办理时间"
            width="190"
          >
            <template #default="scope">
              {{ formatDate(scope.row.doneAt) }}
            </template>
          </el-table-column>
        </el-table>
        <el-empty
          v-if="!doneQuery.isLoading.value && (doneQuery.data.value?.items?.length ?? 0) === 0"
          description="暂无已办"
        />
      </el-tab-pane>

      <el-tab-pane
        label="抄送我的"
        name="cc"
      >
        <el-table
          v-loading="ccQuery.isLoading.value"
          :data="ccQuery.data.value?.items ?? []"
          size="small"
          row-key="id"
        >
          <el-table-column
            prop="docTitle"
            label="单据标题"
            min-width="230"
          />
          <el-table-column
            label="单据编号"
            min-width="250"
          >
            <template #default="scope">
              <span class="font-mono">{{ scope.row.docId }}</span>
            </template>
          </el-table-column>
          <el-table-column
            label="抄送时间"
            width="190"
          >
            <template #default="scope">
              {{ formatDate(scope.row.createdAt) }}
            </template>
          </el-table-column>
          <el-table-column
            label="已读时间"
            width="190"
          >
            <template #default="scope">
              {{ formatDate(scope.row.readAt) }}
            </template>
          </el-table-column>
        </el-table>
        <el-empty
          v-if="!ccQuery.isLoading.value && (ccQuery.data.value?.items?.length ?? 0) === 0"
          description="暂无抄送"
        />
      </el-tab-pane>

      <el-tab-pane
        label="我的委托"
        name="delegations"
      >
        <div class="delegation-toolbar">
          <span class="page-note">限定单据类型；类型留空表示全部类型。</span>
          <el-button
            type="primary"
            @click="openNewDelegation"
          >
            设置委托
          </el-button>
        </div>
        <el-table
          v-loading="delegationQuery.isLoading.value"
          :data="delegationQuery.data.value ?? []"
          size="small"
          row-key="id"
        >
          <el-table-column
            prop="toUserId"
            label="被委托人用户编号"
            min-width="250"
          />
          <el-table-column
            label="单据类型"
            min-width="180"
          >
            <template #default="scope">
              {{ scope.row.docTypes?.join("、") || "全部类型" }}
            </template>
          </el-table-column>
          <el-table-column
            label="有效期间"
            min-width="330"
          >
            <template #default="scope">
              {{ formatDate(scope.row.startAt) }} 至 {{ formatDate(scope.row.endAt) }}
            </template>
          </el-table-column>
          <el-table-column
            prop="status"
            label="状态"
            width="120"
          />
          <el-table-column
            label="操作"
            width="180"
            fixed="right"
          >
            <template #default="scope">
              <el-button
                link
                type="primary"
                @click="openEditDelegation(scope.row)"
              >
                修改
              </el-button>
              <el-button
                link
                type="danger"
                @click="cancelDelegation(scope.row)"
              >
                取消
              </el-button>
            </template>
          </el-table-column>
        </el-table>
        <el-empty
          v-if="!delegationQuery.isLoading.value && (delegationQuery.data.value?.length ?? 0) === 0"
          description="暂无委托"
        />
      </el-tab-pane>
    </el-tabs>

    <el-dialog
      v-model="delegationDialogVisible"
      :title="editingDelegation ? '修改审批委托' : '设置审批委托'"
      width="560px"
    >
      <el-form label-position="top">
        <el-form-item label="被委托人用户编号">
          <el-input
            v-model="delegationForm.toUserId"
            placeholder="UUID"
          />
        </el-form-item>
        <el-form-item label="适用单据类型">
          <el-input
            v-model="delegationForm.docTypes"
            placeholder="例如 WO, DEMO_REQ；留空表示全部"
          />
        </el-form-item>
        <el-form-item label="开始时间">
          <el-date-picker
            v-model="delegationForm.startAt"
            type="datetime"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item label="结束时间">
          <el-date-picker
            v-model="delegationForm.endAt"
            type="datetime"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item label="委托原因">
          <el-input
            v-model="delegationForm.reason"
            type="textarea"
            :rows="3"
            maxlength="200"
            show-word-limit
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="delegationDialogVisible = false">
          取消
        </el-button>
        <el-button
          type="primary"
          :loading="delegationSaving"
          @click="saveDelegation"
        >
          保存
        </el-button>
      </template>
    </el-dialog>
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
  padding: 8px 14px 16px;
}

.delegation-toolbar {
  display: flex;
  margin: 8px 0 14px;
  align-items: center;
  justify-content: space-between;
}

.page-note {
  color: var(--c-text-2);
}
</style>
