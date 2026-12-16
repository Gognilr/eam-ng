<script setup lang="ts">
import { computed } from "vue";
import type { ApprovalTask } from "@/api/approval";
import { localRegisteredRoute } from "@/app/router";
import { formatDateTime } from "@/utils/date-time";
import { availableTaskActions, taskActionLabel, type TaskAction } from "../available-actions";

const props = defineProps<{ task: ApprovalTask; busy: boolean }>();
defineEmits<{ action: [action: TaskAction] }>();
const actions = computed(() => availableTaskActions(props.task));
const changeLink = computed(() => props.task.docType === "EQUIP_CHANGE" && props.task.docId
  ? localRegisteredRoute("/asset/changes/" + props.task.docId) : undefined);
</script>

<template>
  <article class="selected-todo">
    <header class="tool-heading">
      <h2>{{ task.docTitle || task.docType || '审批待办' }}</h2>
      <router-link
        v-if="changeLink"
        :to="changeLink"
      >
        查看变动申请
      </router-link>
    </header>
    <dl class="tool-summary">
      <div>
        <dt>审批节点</dt><dd>{{ task.nodeName || '未提供' }}</dd>
      </div>
      <div>
        <dt>进入时间</dt><dd>{{ formatDateTime(task.createdAt, '未提供') }}</dd>
      </div>
      <div>
        <dt>办理时限</dt><dd>{{ formatDateTime(task.dueAt, '未设置期限') }}</dd>
      </div>
      <div v-if="task.delegatedFromUserName">
        <dt>委托来源</dt><dd>{{ task.delegatedFromUserName }}</dd>
      </div>
      <div>
        <dt>单据标识</dt><dd>{{ task.docId || '未提供' }}</dd>
      </div>
    </dl>
    <div
      v-if="actions.length"
      class="tool-toolbar"
    >
      <el-button
        v-for="action in actions"
        :key="action"
        :disabled="busy"
        :type="action === 'APPROVE' ? 'primary' : action === 'REJECT' ? 'danger' : 'default'"
        @click="$emit('action', action)"
      >
        {{ taskActionLabel(action) }}
      </el-button>
    </div>
    <p v-else>
      当前没有可用的办理操作。
    </p>
  </article>
</template>

<style scoped>
.selected-todo { display: grid; gap: 16px; padding-block: 12px; overflow-wrap: anywhere; }
h2 { margin: 0; font: 700 20px/1.4 var(--font-heading); }
.tool-summary > div { min-width: 0; }
.el-button + .el-button { margin-left: 0; }
</style>
