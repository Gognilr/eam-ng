<script setup lang="ts">
import SiteSummary from "@/modules/permit/SiteSummary.vue";
import ManagementBoard from "@/modules/report/ManagementBoard.vue";
import { computed, onBeforeUnmount, onMounted, ref } from "vue";
import { useQuery, useQueryClient } from "@tanstack/vue-query";
import { useRoute, useRouter } from "vue-router";
import { listCurrentTodos } from "@/api/approval";
import { errorMessage } from "@/api/problem";
import { listLifecycleTodos, listMessages } from "@/api/workbench";
import { localRegisteredRoute } from "@/app/router";
import PageList from "@/components/PageList/PageList.vue";
import { formatDateTime } from "@/utils/date-time";
import { mergeWorkbenchTodos } from "./todo-list";

const router = useRouter();
const route = useRoute();
const cache = useQueryClient();
const pageKey = ["workbench-ui", "message-page"];
const messagePage = ref(cache.getQueryData<number>(pageKey) ?? 1);
const messagePageSize = 10;
// hardcode-ok: 此为工作台单次读取预算，不是待办总量或服务端记录上限。
const lifecycleReadStep = 20;
const lifecycleReadMax = 60;
const lifecycleLimit = computed(() => {
  // 返回工作台保留读取窗口，不保留待办数据；URL 参数只能使用既有预算档位。
  const value = route.query.lifecycleLimit;
  const requested = typeof value === "string" ? Number(value) : 0;
  return Number.isInteger(requested) && String(requested) === value
    && requested >= lifecycleReadStep && requested <= lifecycleReadMax
    && requested % lifecycleReadStep === 0 ? requested : lifecycleReadStep;
});
// 断网令本轮待办及消息回执失效，恢复连接不接受中断前的迟到响应。
const connected = ref(navigator.onLine);
const connectionEpoch = ref(0);
function disconnected(): void {
  if (connected.value) connectionEpoch.value++;
  connected.value = false;
}
function reconnected(): void { connected.value = true; }
onMounted(() => {
  window.addEventListener("offline", disconnected);
  window.addEventListener("online", reconnected);
  if (!navigator.onLine) disconnected();
});
onBeforeUnmount(() => {
  window.removeEventListener("offline", disconnected);
  window.removeEventListener("online", reconnected);
});
const approvalTodos = useQuery({
  queryKey: computed(() => ["approval", "todo", "workbench", connectionEpoch.value] as const),
  queryFn: ({ signal }) => listCurrentTodos({ signal, cache: "no-store" }),
  enabled: connected,
  refetchOnMount: "always",
  refetchOnReconnect: false,
});
const lifecycleTodos = useQuery({
  queryKey: computed(() => ["lifecycle", "todos", lifecycleLimit.value, "workbench", connectionEpoch.value] as const),
  queryFn: ({ queryKey: [, , requested], signal }) => listLifecycleTodos(requested, signal),
  enabled: connected,
  refetchOnMount: "always",
  refetchOnReconnect: false,
});
const messages = useQuery({
  queryKey: computed(() => ["notify", "messages", "workbench", messagePage.value, messagePageSize, connectionEpoch.value] as const),
  queryFn: ({ queryKey: [, , , page, size], signal }) => listMessages(page, size, signal),
  enabled: connected,
  staleTime: 0,
  refetchOnMount: "always",
  refetchOnReconnect: false,
});
const currentMessages = computed(() => connected.value && messages.isSuccess.value
  && !messages.isPaused.value && !messages.isFetching.value ? messages.data.value : undefined);
function changeMessagePage(page: number): void {
  messagePage.value = page;
  cache.setQueryData(pageKey, page);
}
// 两个来源单独判定：重取失败或失去权限时，不继续展示上一次返回的待办。
const loading = computed(() => approvalTodos.isFetching.value || lifecycleTodos.isFetching.value);
const paused = computed(() => !connected.value || approvalTodos.isPaused.value || lifecycleTodos.isPaused.value);
const complete = computed(() => !loading.value && !paused.value
  && approvalTodos.isSuccess.value && lifecycleTodos.isSuccess.value);
const currentLifecycle = computed(() => connected.value && lifecycleTodos.isSuccess.value
  && !lifecycleTodos.isPaused.value && !lifecycleTodos.isFetching.value ? lifecycleTodos.data.value : undefined);
const lifecycleMayHaveMore = computed(() => (currentLifecycle.value?.length ?? 0) >= lifecycleLimit.value);
const canReadMoreLifecycle = computed(() => lifecycleMayHaveMore.value && lifecycleLimit.value < lifecycleReadMax);
const todos = computed(() => connected.value ? mergeWorkbenchTodos(
  approvalTodos.isSuccess.value && !approvalTodos.isPaused.value && !approvalTodos.isFetching.value
    ? approvalTodos.data.value?.items ?? [] : [],
  currentLifecycle.value ?? [],
) : []);
function readMoreLifecycle(): void {
  if (canReadMoreLifecycle.value) {
    const next = Math.min(lifecycleLimit.value + lifecycleReadStep, lifecycleReadMax);
    void router.replace({ query: { ...route.query, lifecycleLimit: String(next) } });
  }
}

function openTodo(route: string | null): void {
  const safeRoute = localRegisteredRoute(route);
  if (safeRoute) void router.push(safeRoute);
}

</script>

<template>
  <section
    class="workbench-page"
    data-page-code="workbench"
  >
    <header class="workbench-heading">
      <div>
        <p class="eyebrow">
          个人工作区
        </p>
        <h1>工作台</h1>
      </div>
      <p class="workbench-caption">
        仅显示当前账号可访问的平台待办和站内消息
      </p>
    </header>

    <ManagementBoard home />
    <SiteSummary v-if="connected" />
    <div class="workbench-grid">
      <PageList
        title="我的待办"
        heading-level="h2"
        :page="1"
        :page-size="todos.length || 1"
        :total="todos.length"
      >
        <template #toolbar>
          <span
            v-if="complete || todos.length"
            class="count-label"
          >
            {{ complete && !lifecycleMayHaveMore ? "" : "已读取 " }}{{ todos.length }} 项
          </span>
        </template>
        <el-alert
          v-if="connected && approvalTodos.error.value"
          type="error"
          :closable="false"
          :title="`审批待办：${errorMessage(approvalTodos.error.value)}`"
          show-icon
        >
          <template #default>
            <el-button
              text
              @click="approvalTodos.refetch()"
            >
              重试审批待办
            </el-button>
          </template>
        </el-alert>
        <el-alert
          v-if="connected && lifecycleTodos.error.value"
          type="error"
          :closable="false"
          :title="`生命周期待办：${errorMessage(lifecycleTodos.error.value)}`"
          show-icon
        >
          <template #default>
            <el-button
              text
              @click="lifecycleTodos.refetch()"
            >
              重试生命周期待办
            </el-button>
          </template>
        </el-alert>
        <p
          v-if="paused"
          class="loading-state"
          role="status"
        >
          网络已断开，尚未核对当前待办。
        </p>
        <p
          v-else-if="loading"
          class="loading-state"
          role="status"
        >
          正在读取待办…
        </p>
        <div
          v-if="todos.length === 0 && complete"
          class="empty-state"
          role="status"
        >
          当前没有平台待办
        </div>
        <ul
          v-else-if="todos.length"
          class="todo-list"
          aria-label="当前用户待办"
        >
          <li
            v-for="todo in todos"
            :key="todo.source + ':' + todo.docType + ':' + todo.id"
            class="todo-row"
          >
            <div class="todo-copy">
              <span class="todo-source">{{ todo.source === "approval" ? "审批" : "生命周期" }}</span>
              <strong>{{ todo.title }}</strong>
              <span class="todo-meta">{{ todo.docType === 'EQUIP_CHANGE' ? '设备变动申请' : todo.docType || '待办' }} · {{ formatDateTime(todo.dueAt, '未设置期限') }}</span>
            </div>
            <el-button
              v-if="localRegisteredRoute(todo.route)"
              :aria-label="'打开 ' + todo.title"
              text
              @click="openTodo(todo.route)"
            >
              打开
            </el-button>
            <span
              v-else
              class="todo-unavailable"
            >入口不可用</span>
          </li>
        </ul>
        <p
          v-if="lifecycleMayHaveMore"
          role="status"
          class="tool-toolbar"
        >
          生命周期待办：已读取 {{ currentLifecycle?.length }} 条，可能还有更多。
          <el-button
            v-if="canReadMoreLifecycle"
            text
            @click="readMoreLifecycle"
          >
            读取更多生命周期待办
          </el-button>
        </p>
      </PageList>

      <PageList
        title="站内消息"
        heading-level="h2"
        :page="messagePage"
        :page-size="messagePageSize"
        :total="currentMessages?.total ?? 0"
        @page-change="changeMessagePage"
      >
        <template #toolbar>
          <el-button
            text
            :loading="messages.isFetching.value"
            :disabled="!connected"
            @click="messages.refetch()"
          >
            刷新
          </el-button>
        </template>
        <p
          v-if="!connected || messages.isPaused.value"
          class="loading-state"
          role="status"
        >
          网络已断开，尚未核对当前站内消息。
        </p>
        <el-alert
          v-else-if="messages.error.value"
          type="error"
          :closable="false"
          :title="errorMessage(messages.error.value)"
          show-icon
        >
          <template #default>
            <el-button
              text
              @click="messages.refetch()"
            >
              重试站内消息
            </el-button>
          </template>
        </el-alert>
        <ul
          v-else-if="currentMessages?.items?.length"
          class="message-list"
          aria-label="当前用户站内消息"
        >
          <li
            v-for="message in currentMessages.items"
            :key="message.id"
            class="message-row"
          >
            <div class="message-title-row">
              <strong>{{ message.title }}</strong>
              <span
                v-if="!message.readAt"
                class="unread-mark"
              >未读</span>
            </div>
            <p>{{ message.body }}</p>
            <time
              v-if="message.createdAt"
              :datetime="message.createdAt"
            >{{ formatDateTime(message.createdAt) }}</time>
          </li>
        </ul>
        <div
          v-else-if="currentMessages"
          class="empty-state"
        >
          当前没有站内消息
        </div>
        <div
          v-else
          class="loading-state"
          role="status"
        >
          正在读取站内消息…
        </div>
      </PageList>
    </div>
  </section>
</template>

<style scoped>
.workbench-page { display: grid; gap: 22px; }
.workbench-heading { display: flex; align-items: end; justify-content: space-between; gap: 20px; border-bottom: 1px solid var(--c-line); padding-bottom: 18px; }
.workbench-heading h1 { margin: 0; font: 700 26px/1.25 var(--font-heading); }
.eyebrow { margin: 0 0 6px; color: var(--c-text-2); font: 12px var(--font-mono); letter-spacing: .04em; }
.workbench-caption, .count-label { color: var(--c-text-2); font-size: 12px; }
.workbench-grid { display: grid; grid-template-columns: minmax(0, 1.1fr) minmax(300px, .9fr); align-items: start; gap: 18px; }
.todo-list, .message-list { margin: 0; padding: 0; list-style: none; }
.todo-row, .message-row { display: flex; align-items: center; justify-content: space-between; gap: 14px; border-bottom: 1px solid var(--c-line); padding: 13px 2px; }
.todo-copy { display: grid; min-width: 0; gap: 4px; overflow-wrap: anywhere; }
.todo-unavailable { flex-shrink: 0; font-size: 12px; color: var(--c-text-2); }
.todo-source, .todo-meta, .message-row time { color: var(--c-text-2); font-size: 12px; }
.message-row { display: block; overflow-wrap: anywhere; }
.message-title-row { display: flex; justify-content: space-between; gap: 12px; }
.message-row p { margin: 7px 0; white-space: pre-wrap; overflow-wrap: anywhere; }
.unread-mark { color: var(--c-alarm); font-size: 12px; }
.empty-state, .loading-state { padding: 22px 0; color: var(--c-text-2); font-size: 13px; }
@media (max-width: 900px) { .workbench-grid { grid-template-columns: 1fr; } .workbench-heading { align-items: start; flex-direction: column; } }
</style>
