<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useMutation, useQuery, useQueryClient } from "@tanstack/vue-query";
import { useRouter } from "vue-router";
import {
  acknowledgeMessage,
  listMessages,
  markAllMessagesRead,
  markMessageRead,
  type NotifyMessage,
} from "@/api/notify";
import { errorMessage } from "@/api/problem";
import { messageListState } from "../message-list-state";

import { useAuthStore } from "@/app/stores/auth";
import NotifyPreferencesDialog from "../components/NotifyPreferencesDialog.vue";

const auth = useAuthStore();
const page = ref(1);
const unreadOnly = ref(false);
const category = ref("");
const settingsOpen = ref(false);
watch(() => auth.user?.id, () => { settingsOpen.value = false; }, { flush: "sync" });
const notificationPermission = ref(
  typeof window !== "undefined" && "Notification" in window ? Notification.permission : "unsupported",
);
const queryClient = useQueryClient();
const router = useRouter();

const queryKey = computed(() => [
  "notify",
  "messages",
  page.value,
  unreadOnly.value,
  category.value,
]);
const query = useQuery({
  queryKey,
  queryFn: () => listMessages(page.value, 20, {
    unread: unreadOnly.value ? true : undefined,
    category: category.value || undefined,
  }),
});
const listState = computed(() => messageListState(query.status.value, query.fetchStatus.value));
const visiblePage = computed(() => listState.value === "ready" ? query.data.value : undefined);
const messages = computed(() => visiblePage.value?.items ?? []);

const refreshMessages = async (): Promise<void> => {
  await queryClient.invalidateQueries({ queryKey: ["notify", "messages"] });
};
const readMutation = useMutation({ mutationFn: markMessageRead, onSuccess: refreshMessages });
const ackMutation = useMutation({ mutationFn: acknowledgeMessage, onSuccess: refreshMessages });
const readAllMutation = useMutation({ mutationFn: markAllMessagesRead, onSuccess: refreshMessages });
watch([unreadOnly, category], () => {
  page.value = 1;
});

function formatDate(value: string | undefined): string {
  return value ? new Date(value).toLocaleString("zh-CN", { hour12: false }) : "—";
}

function categoryLabel(value: string | undefined): string {
  const labels: Record<string, string> = {
    URGENT: "紧急",
    TODO: "待办",
    WARNING: "预警",
    DUE: "到期提醒",
    RESULT: "结果通知",
  };
  return value ? labels[value] ?? value : "—";
}

function hasAction(message: NotifyMessage, action: string): boolean {
  return message.availableActions?.includes(action) ?? false;
}

async function openMessage(message: NotifyMessage): Promise<void> {
  if (!hasAction(message, "open")) return;
  const route = message.documents?.find((document) => document.route)?.route;
  if (route) await router.push(route);
}

async function enableBrowserNotifications(): Promise<void> {
  if (typeof window === "undefined" || !("Notification" in window)) return;
  notificationPermission.value = await Notification.requestPermission();
}

function readMessage(message: NotifyMessage): void {
  if (message.id) readMutation.mutate(message.id);
}

function acknowledge(message: NotifyMessage): void {
  if (message.id) ackMutation.mutate(message.id);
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
      <div class="header-actions">
        <span
          v-if="visiblePage"
          class="count"
        >共 {{ visiblePage.total ?? 0 }} 条</span>
        <el-button @click="settingsOpen = true">
          通知设置
        </el-button>
        <el-button
          v-if="notificationPermission === 'default'"
          @click="enableBrowserNotifications"
        >
          开启桌面通知
        </el-button>
        <el-button
          :disabled="messages.length === 0 || readAllMutation.isPending.value"
          :loading="readAllMutation.isPending.value"
          @click="readAllMutation.mutate()"
        >
          全部标为已读
        </el-button>
      </div>
    </header>

    <div class="filters">
      <el-checkbox v-model="unreadOnly">
        只看未读
      </el-checkbox>
      <el-select
        v-model="category"
        aria-label="按类别筛选"
        clearable
        placeholder="全部类别"
        class="category-filter"
      >
        <el-option
          label="紧急"
          value="URGENT"
        />
        <el-option
          label="待办"
          value="TODO"
        />
        <el-option
          label="预警"
          value="WARNING"
        />
        <el-option
          label="到期提醒"
          value="DUE"
        />
        <el-option
          label="结果通知"
          value="RESULT"
        />
      </el-select>
    </div>

    <div class="panel table-panel">
      <el-alert
        v-if="listState === 'failed'"
        :title="`读取消息失败：${errorMessage(query.error.value)}`"
        type="error"
        :closable="false"
        show-icon
      >
        <el-button
          text
          :loading="query.isFetching.value"
          @click="query.refetch()"
        >
          重新读取消息
        </el-button>
      </el-alert>
      <p
        v-else-if="listState === 'offline'"
        class="page-note"
        role="status"
      >
        网络已断开，当前消息尚未读取。
      </p>
      <p
        v-else-if="listState === 'loading'"
        class="page-note"
        role="status"
      >
        正在读取消息…
      </p>
      <el-table
        v-else
        :data="messages"
        empty-text="暂无消息"
        size="small"
        row-key="id"
      >
        <el-table-column
          label="类别"
          width="120"
        >
          <template #default="scope">
            <span class="status-text">{{ categoryLabel(scope.row.category) }}</span>
          </template>
        </el-table-column>
        <el-table-column
          label="状态"
          width="110"
        >
          <template #default="scope">
            <span class="status-text">{{ scope.row.readAt ? "已读" : "未读" }}</span>
            <span
              v-if="scope.row.ackedAt"
              class="status-note"
            > · 已确认</span>
            <span
              v-else-if="scope.row.handledAt"
              class="status-note"
            > · 已处理</span>
          </template>
        </el-table-column>
        <el-table-column
          prop="title"
          label="标题"
          min-width="180"
        />
        <el-table-column
          prop="body"
          label="内容"
          min-width="260"
        />
        <el-table-column
          label="关联单据"
          min-width="170"
        >
          <template #default="scope">
            <span
              v-if="scope.row.documents?.length"
              class="font-mono"
            >
              {{ scope.row.documents.length }} 条
            </span>
            <span
              v-else
              class="status-note"
            >—</span>
          </template>
        </el-table-column>
        <el-table-column
          label="时间"
          width="180"
        >
          <template #default="scope">
            <span class="font-mono">{{ formatDate(scope.row.createdAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column
          label="操作"
          width="220"
          fixed="right"
        >
          <template #default="scope">
            <div class="row-actions">
              <el-button
                v-if="hasAction(scope.row, 'read')"
                link
                :disabled="readMutation.isPending.value"
                @click="readMessage(scope.row)"
              >
                标为已读
              </el-button>
              <el-button
                v-if="hasAction(scope.row, 'ack')"
                link
                :disabled="ackMutation.isPending.value"
                @click="acknowledge(scope.row)"
              >
                确认收到
              </el-button>
              <el-button
                v-if="hasAction(scope.row, 'open')"
                link
                @click="openMessage(scope.row)"
              >
                打开
              </el-button>
            </div>
          </template>
        </el-table-column>
      </el-table>
      <div
        v-if="visiblePage"
        class="table-footer"
      >
        <el-pagination
          v-model:current-page="page"
          :page-size="visiblePage.size ?? 20"
          :total="visiblePage.total ?? 0"
          layout="prev, pager, next"
          small
        />
      </div>
      <el-alert
        v-if="readMutation.isError.value || ackMutation.isError.value || readAllMutation.isError.value"
        title="通知操作失败，请重试。"
        type="error"
        :closable="false"
      />
    </div>

    <NotifyPreferencesDialog
      v-if="settingsOpen"
      @close="settingsOpen = false"
    />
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

.header-actions,
.row-actions {
  display: flex;
  align-items: center;
  gap: 10px;
}

.count,
.status-text,
.status-note {
  color: var(--c-text-2);
}

.count {
  font-family: var(--font-mono);
}

.filters {
  display: flex;
  align-items: center;
  gap: 22px;
  margin-bottom: 12px;
}

.category-filter {
  width: 170px;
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

@media (max-width: 760px) {
  .page-header {
    align-items: flex-start;
    flex-direction: column;
    gap: 14px;
  }

  .filters {
    flex-wrap: wrap;
  }
}
</style>
