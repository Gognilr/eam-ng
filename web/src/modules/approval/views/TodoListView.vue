<script setup lang="ts">
import { computed, reactive, ref, watch } from "vue";
import { useRoute } from "vue-router";
import { useQuery, useQueryClient } from "@tanstack/vue-query";
import { ElMessage, ElMessageBox } from "element-plus";
import { errorMessage } from "@/api/problem";
import { createDelegation, listDelegations, updateDelegation, type ApprovalDelegation } from "@/api/approval";
import { formatDateTime } from "@/utils/date-time";
import { delegationTimeFormat, delegationTimeForSave, showBeijingDelegationTime } from "../delegation-time";
import { isCancel, isUuid } from "../input";
import PendingApprovals from "../components/PendingApprovals.vue";
import ApprovalHistoryTable from "../components/ApprovalHistoryTable.vue";
import { useVerificationAccess, verificationPath } from "@/modules/asset/verification-access";

type WorkbenchTab = "todo" | "done" | "cc" | "delegations";

const queryClient = useQueryClient();
const route = useRoute();
const { allowed: canReviewVerification } = useVerificationAccess();
const targeted = computed(() => route.query.taskId !== undefined);
const count = ref<number>();
const activeTab = ref<WorkbenchTab>("todo");
const delegationDialogVisible = ref(false);
const editingDelegation = ref<ApprovalDelegation>();
const delegationSaving = ref(false);
const delegationForm = reactive({
  toUserId: "",
  docTypes: "",
  startAt: showBeijingDelegationTime(new Date(Date.now() + 60_000)),
  endAt: showBeijingDelegationTime(new Date(Date.now() + 86_400_000)),
  reason: "",
});

const delegationQuery = useQuery({
  queryKey: ["approval", "delegations"],
  queryFn: ({ signal }) => listDelegations(signal),
  enabled: computed(() => activeTab.value === "delegations"),
});
const delegationRows = computed(() => activeTab.value === "delegations"
  && delegationQuery.isSuccess.value && !delegationQuery.isPaused.value
  && !delegationQuery.isFetching.value ? delegationQuery.data.value : undefined);
watch(() => route.query.taskId, () => {
  if (route.name === "approval-todo") activeTab.value = "todo";
});

function openNewDelegation(): void {
  editingDelegation.value = undefined;
  Object.assign(delegationForm, {
    toUserId: "",
    docTypes: "",
    startAt: showBeijingDelegationTime(new Date(Date.now() + 60_000)),
    endAt: showBeijingDelegationTime(new Date(Date.now() + 86_400_000)),
    reason: "",
  });
  delegationDialogVisible.value = true;
}

function openEditDelegation(delegation: ApprovalDelegation): void {
  editingDelegation.value = delegation;
  Object.assign(delegationForm, {
    toUserId: delegation.toUserId ?? "",
    docTypes: delegation.docTypes?.join(", ") ?? "",
    startAt: showBeijingDelegationTime(delegation.startAt),
    endAt: showBeijingDelegationTime(delegation.endAt),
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
  const startAt = delegationTimeForSave(delegationForm.startAt, editingDelegation.value?.startAt);
  const endAt = delegationTimeForSave(delegationForm.endAt, editingDelegation.value?.endAt);
  if (!startAt || !endAt || Date.parse(startAt) >= Date.parse(endAt)) {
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
      startAt,
      endAt,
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
  <section :data-page-code="targeted && activeTab === 'todo' ? 'approval.task.detail' : 'approval.task.list'">
    <header class="page-header">
      <div>
        <p class="eyebrow">
          APPROVAL · WORKBENCH
        </p>
        <h1 class="page-heading">
          我的审批
        </h1>
        <div
          v-if="targeted"
          class="page-note tool-toolbar"
        >
          <router-link
            to="/"
            data-return
          >
            返回工作台
          </router-link>
          <router-link to="/approval/todo">
            查看全部待办
          </router-link>
        </div>
      </div>
      <span
        v-if="activeTab === 'todo' && count != null && !targeted"
        class="count"
      >{{ count }} 项待办</span>
    </header>

    <p
      v-if="canReviewVerification"
      class="tool-toolbar"
    >
      <router-link :to="verificationPath">
        现场核对复核
      </router-link>
    </p>

    <el-tabs
      v-model="activeTab"
      class="panel table-panel"
    >
      <el-tab-pane
        label="我的待办"
        name="todo"
      >
        <PendingApprovals
          :active="activeTab === 'todo'"
          @count="count = $event"
        />
      </el-tab-pane>

      <el-tab-pane
        label="我的已办"
        name="done"
      >
        <ApprovalHistoryTable
          kind="done"
          :active="activeTab === 'done'"
        />
      </el-tab-pane>

      <el-tab-pane
        label="抄送我的"
        name="cc"
      >
        <ApprovalHistoryTable
          kind="cc"
          :active="activeTab === 'cc'"
        />
      </el-tab-pane>

      <el-tab-pane
        label="我的委托"
        name="delegations"
      >
        <p
          v-if="delegationQuery.isPaused.value"
          role="status"
        >
          网络已断开，尚未核对当前委托。
        </p>
        <p
          v-else-if="delegationQuery.isFetching.value"
          role="status"
        >
          正在读取审批委托…
        </p>
        <el-alert
          v-else-if="delegationQuery.isError.value"
          :title="'委托读取失败：' + errorMessage(delegationQuery.error.value)"
          type="error"
          :closable="false"
        >
          <el-button
            text
            @click="delegationQuery.refetch()"
          >
            重试读取
          </el-button>
        </el-alert>
        <div
          v-if="delegationRows"
          class="delegation-toolbar"
        >
          <span class="page-note">限定单据类型；类型留空表示全部类型。</span>
          <el-button
            type="primary"
            @click="openNewDelegation"
          >
            设置委托
          </el-button>
        </div>
        <el-table
          v-if="delegationRows?.length"
          :data="delegationRows"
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
            label="有效期间（北京时间）"
            min-width="330"
          >
            <template #default="scope">
              {{ formatDateTime(scope.row.startAt, "—") }} 至 {{ formatDateTime(scope.row.endAt, "—") }}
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
          v-else-if="delegationRows"
          description="暂无审批委托"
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
        <el-form-item label="开始时间（北京时间）">
          <el-date-picker
            v-model="delegationForm.startAt"
            type="datetime"
            :format="delegationTimeFormat"
            :value-format="delegationTimeFormat"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item label="结束时间（北京时间）">
          <el-date-picker
            v-model="delegationForm.endAt"
            type="datetime"
            :format="delegationTimeFormat"
            :value-format="delegationTimeFormat"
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
