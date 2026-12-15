<script setup lang="ts">
import { computed, ref } from "vue";
import { useQuery } from "@tanstack/vue-query";
import { useRouter } from "vue-router";
import { listTodos } from "@/api/approval";
import { errorMessage } from "@/api/problem";
import { listLifecycleTodos, listMessages } from "@/api/workbench";
import { localRegisteredRoute } from "@/app/router";
import PageList from "@/components/PageList/PageList.vue";
import { mergeWorkbenchTodos } from "./todo-list";

const router = useRouter();
const approvalTodos = useQuery({
  queryKey: ["approval", "todo"],
  queryFn: listTodos,
});
const lifecycleTodos = useQuery({
  queryKey: ["lifecycle", "todos", 20],
  queryFn: () => listLifecycleTodos(20),
});
const messagePage = ref(1);
const messagePageSize = 10;
const messages = useQuery({
  queryKey: computed(() => ["notify", "messages", messagePage.value, messagePageSize] as const),
  queryFn: ({ queryKey: [, , page, size] }) => listMessages(page, size),
});
function changeMessagePage(page: number): void {
  messagePage.value = page;
}
const todos = computed(() =>
  mergeWorkbenchTodos(approvalTodos.data.value?.items ?? [], lifecycleTodos.data.value ?? []),
);

function openTodo(route: string | null): void {
  const safeRoute = localRegisteredRoute(route);
  if (safeRoute) void router.push(safeRoute);
}

function formatDueAt(value: string | null): string {
  if (!value) return "未设置期限";
  const date = new Date(value);
  return Number.isNaN(date.getTime()) ? "未设置期限" : date.toLocaleString("zh-CN");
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

    <div class="workbench-grid">
      <PageList
        title="我的待办"
        heading-level="h2"
        :page="1"
        :page-size="todos.length || 1"
        :total="todos.length"
      >
        <template #toolbar>
          <span class="count-label">{{ todos.length }} 项</span>
        </template>
        <el-alert
          v-if="approvalTodos.error.value"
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
          v-if="lifecycleTodos.error.value"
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
        <div
          v-if="todos.length === 0 && approvalTodos.isSuccess.value && lifecycleTodos.isSuccess.value"
          class="empty-state"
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
            :key="todo.id"
            class="todo-row"
          >
            <div class="todo-copy">
              <span class="todo-source">{{ todo.source === "approval" ? "审批" : "生命周期" }}</span>
              <strong>{{ todo.title }}</strong>
              <span class="todo-meta">{{ todo.docType }} · {{ formatDueAt(todo.dueAt) }}</span>
            </div>
            <el-button
              v-if="localRegisteredRoute(todo.route)"
              text
              @click="openTodo(todo.route)"
            >
              打开
            </el-button>
          </li>
        </ul>
      </PageList>

      <PageList
        title="站内消息"
        heading-level="h2"
        :page="messagePage"
        :page-size="messagePageSize"
        :total="messages.data.value?.total ?? 0"
        @page-change="changeMessagePage"
      >
        <template #toolbar>
          <el-button
            text
            :loading="messages.isFetching.value"
            @click="messages.refetch()"
          >
            刷新
          </el-button>
        </template>
        <el-alert
          v-if="messages.error.value"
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
          v-else-if="messages.data.value?.items?.length"
          class="message-list"
          aria-label="当前用户站内消息"
        >
          <li
            v-for="message in messages.data.value.items"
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
            >{{ new Date(message.createdAt).toLocaleString("zh-CN") }}</time>
          </li>
        </ul>
        <div
          v-else-if="!messages.isPending.value"
          class="empty-state"
        >
          当前没有站内消息
        </div>
        <div
          v-if="messages.isPending.value"
          class="loading-state"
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
.workbench-heading h1 { margin: 0; font: 700 26px/1.25 var(--font-serif); }
.eyebrow { margin: 0 0 6px; color: var(--c-text-2); font: 12px var(--font-mono); letter-spacing: .04em; }
.workbench-caption, .count-label { color: var(--c-text-2); font-size: 12px; }
.workbench-grid { display: grid; grid-template-columns: minmax(0, 1.1fr) minmax(300px, .9fr); align-items: start; gap: 18px; }
.todo-list, .message-list { margin: 0; padding: 0; list-style: none; }
.todo-row, .message-row { display: flex; align-items: center; justify-content: space-between; gap: 14px; border-bottom: 1px solid var(--c-line); padding: 13px 2px; }
.todo-copy { display: grid; gap: 4px; }
.todo-source, .todo-meta, .message-row time { color: var(--c-text-2); font-size: 12px; }
.message-row { display: block; }
.message-title-row { display: flex; justify-content: space-between; gap: 12px; }
.message-row p { margin: 7px 0; white-space: pre-wrap; overflow-wrap: anywhere; }
.unread-mark { color: var(--c-alarm); font-size: 12px; }
.empty-state, .loading-state { padding: 22px 0; color: var(--c-text-2); font-size: 13px; }
@media (max-width: 900px) { .workbench-grid { grid-template-columns: 1fr; } .workbench-heading { align-items: start; flex-direction: column; } }
</style>
