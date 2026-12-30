<script setup lang="ts">
import { computed } from "vue";
import { useRoute } from "vue-router";
import { useAuthStore } from "@/app/stores/auth";
import { flattenMenuTree } from "@/app/router";
import { client, unwrap } from "@/api/client";
import { inspection } from "@/api/inspection";
import { ApiError, httpStatus } from "@/api/problem";
import { formatDateTime } from "@/utils/date-time";
import TaskExecutionPanel from "../components/TaskExecutionPanel.vue";
import { pointStatus } from "../execution-facts";
import { frequencies, itemTypes, layers, taskStates } from "../labels";
import { equipmentLabel } from "../references";
import { useInspectionRead } from "../requests";

const route = useRoute();
const auth = useAuthStore();
const id = computed(() => (typeof route.params.id === "string" ? route.params.id : undefined));
const planMenu = computed(
  () =>
    auth.can("inspection:plan:edit") &&
    flattenMenuTree(auth.user?.menus).some((menu) => menu.routePath === "/inspection/plans"),
);
const detail = useInspectionRead(
  () => id.value,
  async (taskId, signal) => {
    const result = await inspection.task(taskId, signal);
    if (result.task?.id !== taskId) {
      throw new ApiError(httpStatus.notFound, { detail: "当前任务原件不可查看。" });
    }
    return result;
  },
);
const originalPlan = computed(() => detail.data.value?.snapshot?.definition);
const task = computed(() => detail.data.value?.task);
const switched = useInspectionRead(
  () => task.value?.targetKind === "SWITCH" ? task.value.id : undefined,
  (id, signal) => client.GET("/api/v1/inspection/tasks/{id}/switch", { signal, cache: "no-store", params: { path: { id } } }).then(unwrap),
);
const receipt = computed(() => switched.data.value?.receipt);
const pointNames = computed(
  () =>
    new Map(
      (detail.data.value?.snapshot?.target?.stops ?? []).map((stop) => [stop.seq, stop.name]),
    ),
);
const deviceNames = computed(() => {
  const machines =
    detail.data.value?.snapshot?.target?.stops?.flatMap((stop) => stop.equipment ?? []) ?? [];
  return new Map(
    machines.map((row) => [
      row.machine?.equipmentId,
      row.machine ? equipmentLabel(row.machine) : "设备名称暂不可用",
    ]),
  );
});
const orgs = useInspectionRead(
  () => (task.value ? true : undefined),
  (_, signal) => inspection.orgs(signal),
  false,
);
const posts = useInspectionRead(() => task.value?.execPostOrgId, inspection.posts, false);
const assignee = computed(() =>
  task.value?.execPostId
    ? posts.data.value?.find((row) => row.id === task.value?.execPostId)?.name
    : orgs.data.value?.find((row) => row.id === task.value?.execOrgId)?.name,
);

const boardQuery = computed(() => {
  const query = { ...route.query };
  delete query.recordsPage;
  return query;
});
</script>

<template>
  <div class="inspection-stack">
    <RouterLink
      :to="{ path: '/inspection/tasks', query: boardQuery }"
      class="inspection-back"
    >
      返回巡检任务列表
    </RouterLink>
    <section class="inspection-panel">
      <h1>{{ task?.planName ?? "巡检任务详情" }}</h1>
      <p
        v-if="detail.busy.value"
        role="status"
      >
        正在读取任务原版…
      </p>
      <p
        v-else-if="detail.failure.value"
        role="alert"
      >
        {{ detail.failure.value }}
        <button
          type="button"
          @click="detail.refresh"
        >
          重新读取
        </button>
      </p>
      <template v-else-if="task">
        <div class="inspection-line">
          <strong>{{
            task.status ? (taskStates[task.status] ?? "状态暂不可用") : "状态暂不可用"
          }}</strong>
          <span>原计划版本 {{ task.planVersion ?? "—" }}</span>
          <span v-if="task.layer">{{ layers[task.layer] }}</span>
          <RouterLink
            v-if="planMenu && task.planId"
            :to="{ path: '/inspection/plans/' + task.planId }"
          >
            查看来源计划
          </RouterLink>
        </div>
        <p>
          工厂时间 · {{ formatDateTime(task.windowStart, "—") }} 至
          {{ formatDateTime(task.windowEnd, "—") }}
        </p>
        <nav
          class="inspection-line"
          aria-label="按任务原引用查询"
        >
          <RouterLink
            v-if="task.targetKind === 'ROUTE' && task.targetId"
            :to="{ path: '/inspection/tasks', query: { route: task.targetId } }"
          >
            查询原路线的任务
          </RouterLink>
          <RouterLink
            v-if="task.execOrgId"
            :to="{ path: '/inspection/tasks', query: { team: task.execOrgId } }"
          >
            查询原作业组的任务
          </RouterLink>
          <RouterLink
            v-if="task.execPostId"
            :to="{ path: '/inspection/tasks', query: { post: task.execPostId } }"
          >
            查询原岗位的任务
          </RouterLink>
        </nav>
        <p>原分派{{ task.execPostId ? "岗位" : "作业组" }} · {{ assignee ?? "名称暂不可用" }}</p>
        <p v-if="task.startedAt || task.completedAt">
          开始 · {{ formatDateTime(task.startedAt, "—") }} / 完成 ·
          {{ formatDateTime(task.completedAt, "—") }}
        </p>
        <p v-if="task.withdrawnAt">
          撤回 · {{ formatDateTime(task.withdrawnAt) }} ·
          {{ task.withdrawReason ?? "未返回原因" }}
        </p>
        <p v-if="task.suspicious">
          服务端已标记为可疑任务。
        </p>
        <p v-if="originalPlan">
          原目标 · {{ detail.data.value?.snapshot?.target?.name ?? "名称暂不可用" }} · 版本
          {{ originalPlan.targetVersion }} · {{ frequencies[originalPlan.frequency.kind] }} ·
          {{ originalPlan.windowMinutes }} 分钟
        </p>
        <p>
          打卡 {{ task.pointDone ?? "—" }} / {{ task.pointTotal ?? "—" }} · 检查
          {{ task.itemDone ?? "—" }} / {{ task.itemTotal ?? "—" }} · 异常
          {{ task.abnormalCount ?? "—" }}
        </p>
        <fieldset v-if="detail.data.value?.points?.length">
          <legend>原打卡点</legend>
          <ol>
            <li
              v-for="point in detail.data.value.points"
              :key="point.id"
            >
              {{ pointNames.get(point.seq) ?? "点位名称暂不可用" }}
              · {{ pointStatus(point.status) }}
              <span v-if="point.checkinAt"> · {{ formatDateTime(point.checkinAt) }}</span>
              <span v-if="point.tooFast"> · 间隔可疑</span>
            </li>
          </ol>
        </fieldset>
        <fieldset v-if="detail.data.value?.snapshot?.checks?.length">
          <legend>原设备与检查项</legend>
          <ul>
            <li
              v-for="entry in detail.data.value.snapshot.checks"
              :key="entry.equipmentId"
            >
              {{ deviceNames.get(entry.equipmentId) ?? "设备名称暂不可用" }}
              <span v-if="entry.skipReason"> · {{ entry.skipReason }}</span>
              <ul v-if="entry.items?.length">
                <li
                  v-for="item in entry.items"
                  :key="item.id"
                >
                  {{ item.item?.name }} · {{ item.item ? itemTypes[item.item.itemType] : "—" }} ·
                  版本 {{ item.version ?? "—" }}
                </li>
              </ul>
            </li>
          </ul>
        </fieldset>
      </template>
    </section>
    <section
      v-if="task?.targetKind === 'SWITCH'"
      class="inspection-panel"
    >
      <h2>主备切换 · {{ switched.data.value?.checkpoint ?? "未指定打卡点" }}</h2>
      <p
        v-if="switched.failure.value"
        role="alert"
      >
        {{ switched.failure.value }}
      </p>
      <template v-else-if="receipt">
        <p>现场 {{ formatDateTime(receipt.occurredAt) }} · 接收 {{ formatDateTime(receipt.receivedAt) }} · 操作人 {{ receipt.personId }}</p>
        <p
          v-for="machine in switched.data.value?.machines?.filter(m => m.equipmentId === receipt?.outgoing || m.equipmentId === receipt?.incoming)"
          :key="machine.equipmentId"
        >
          {{ machine.equipmentId === receipt.outgoing ? "切出 · 运行 → 备用" : "切入 · 备用 → 运行" }} · {{ machine.equipCode }} {{ machine.name }}
          <RouterLink
            v-if="machine.equipmentId && auth.can('asset:equipment:view')"
            :to="'/asset/equipments/' + machine.equipmentId + '/run-events'"
          >
            运行履历
          </RouterLink>
        </p>
        <p>操作号 {{ receipt.operationId }} · {{ receipt.timing === 'LATE' ? "超时完成" : receipt.timing === 'DELAYED_UPLOAD' ? "迟传" : "窗内完成" }}</p>
      </template>
      <p v-else>
        尚无切换回执
      </p>
    </section>
    <TaskExecutionPanel
      v-if="id && task && task.targetKind !== 'SWITCH' && task.id === id && auth.can('inspection:record:view')"
      :task-id="id"
      :task-version="task.version"
      :snapshot="detail.data.value?.snapshot"
      @refresh-task="detail.refresh"
    />
  </div>
</template>
