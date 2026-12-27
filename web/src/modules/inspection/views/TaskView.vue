<script setup lang="ts">
import { computed, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import { useAuthStore } from "@/app/stores/auth";
import { flattenMenuTree } from "@/app/router";
import PageList from "@/components/PageList/PageList.vue";
import { inspection, type TaskQuery } from "@/api/inspection";
import { formatDateTime } from "@/utils/date-time";
import ReferencePicker from "../components/ReferencePicker.vue";
import { frequencies, itemTypes, layers, taskStates } from "../labels";
import { queryPage, queryText } from "../navigation";
import { equipmentLabel, named, type Choice } from "../references";
import { pageSize, useInspectionRead } from "../requests";

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();
const id = computed(() => (typeof route.params.id === "string" ? route.params.id : undefined));
const page = computed(() => queryPage(route.query));
const from = ref(queryText(route.query, "from"));
const to = ref(queryText(route.query, "to"));
const status = ref(queryText(route.query, "status"));
const unit = ref(named(queryText(route.query, "unit")));
const team = ref(named(queryText(route.query, "team")));
const org = ref<Choice>();
const post = ref(named(queryText(route.query, "post")));
const routeTarget = ref(named(queryText(route.query, "route")));
const validation = ref("");
const plan = computed(() => queryText(route.query, "plan"));
const planMenu = computed(
  () =>
    auth.can("inspection:plan:edit") &&
    flattenMenuTree(auth.user?.menus).some((menu) => menu.routePath === "/inspection/plans"),
);
const routeKind = computed(() =>
  auth.can("inspection:plan:edit")
    ? "plan-route"
    : auth.can("inspection:route:edit")
      ? "task-route"
      : undefined,
);

function taskStatus(value: string): TaskQuery["status"] {
  return Object.hasOwn(taskStates, value) ? (value as keyof typeof taskStates) : undefined;
}

const list = useInspectionRead(
  (): TaskQuery | undefined =>
    id.value
      ? undefined
      : {
          page: page.value,
          size: pageSize,
          planId: plan.value || undefined,
          unitId: queryText(route.query, "unit") || undefined,
          execOrgId: queryText(route.query, "team") || undefined,
          execPostId: queryText(route.query, "post") || undefined,
          routeId: queryText(route.query, "route") || undefined,
          status: taskStatus(queryText(route.query, "status")),
          from: queryText(route.query, "from") || undefined,
          to: queryText(route.query, "to") || undefined,
        },
  inspection.tasks,
);
const detail = useInspectionRead(() => id.value, inspection.task);
const originalPlan = computed(() => detail.data.value?.snapshot?.definition);
const task = computed(() => detail.data.value?.task);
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

function apply(reset = false) {
  validation.value = "";
  if (reset) {
    from.value = to.value = status.value = "";
    unit.value = team.value = post.value = org.value = routeTarget.value = undefined;
  } else if (from.value && to.value && from.value > to.value) {
    validation.value = "查询起日不能晚于止日。";
    return;
  }
  void router.replace({
    query: {
      plan: reset ? undefined : plan.value || undefined,
      unit: unit.value?.id,
      team: team.value?.id,
      post: post.value?.id,
      route: routeTarget.value?.id,
      from: from.value || undefined,
      to: to.value || undefined,
      status: taskStatus(status.value),
    },
  });
}
</script>

<template>
  <div class="inspection-stack">
    <PageList
      v-if="!id"
      title="巡检任务"
      :page="page"
      :page-size="pageSize"
      :total="list.data.value?.total ?? 0"
      @page-change="router.replace({ query: { ...route.query, page: $event } })"
    >
      <template #filters>
        <form
          class="inspection-stack"
          @submit.prevent="apply()"
        >
          <p v-if="plan">
            已按进入时的计划筛选。
            <RouterLink
              v-if="planMenu"
              :to="{ path: '/inspection/plans/' + plan }"
              >返回该计划</RouterLink
            >
          </p>
          <div class="inspection-line">
            <label
              >窗口起始日从
              <input
                v-model="from"
                type="date"
            /></label>
            <label
              >至
              <input
                v-model="to"
                type="date"
                :min="from || undefined"
            /></label>
            <label
              >任务状态
              <select v-model="status">
                <option value="">全部</option>
                <option
                  v-for="(title, value) in taskStates"
                  :key="value"
                  :value="value"
                >
                  {{ title }}
                </option>
              </select>
            </label>
          </div>
          <details :open="!!(unit || team || post || routeTarget)">
            <summary>装置、路线与执行分派</summary>
            <ReferencePicker
              kind="unit"
              caption="装置"
              :selected="unit"
              clearable
              @select="unit = $event"
              @clear="unit = undefined"
            />
            <ReferencePicker
              v-if="routeKind"
              :kind="routeKind"
              caption="路线"
              :selected="routeTarget"
              clearable
              @select="routeTarget = $event"
              @clear="routeTarget = undefined"
            />
            <p v-else>可从获权任务原版按其路线继续查询。</p>
            <ReferencePicker
              kind="team"
              caption="班组"
              :selected="team"
              clearable
              @select="
                team = $event;
                post = undefined;
              "
              @clear="team = undefined"
            />
            <ReferencePicker
              kind="org"
              caption="岗位所属单位"
              :selected="org"
              @select="
                org = $event;
                post = undefined;
              "
            />
            <ReferencePicker
              v-if="org || post"
              kind="post"
              caption="岗位"
              :parent-id="org?.id"
              :selected="post"
              clearable
              @select="
                post = $event;
                team = undefined;
              "
              @clear="post = undefined"
            />
          </details>
          <p
            v-if="validation"
            role="alert"
          >
            {{ validation }}
          </p>
          <div class="inspection-line">
            <button type="submit">查询</button>
            <button
              type="button"
              @click="apply(true)"
            >
              重置
            </button>
          </div>
        </form>
      </template>
      <p
        v-if="list.busy.value"
        role="status"
      >
        正在读取巡检任务…
      </p>
      <p
        v-else-if="list.failure.value"
        role="alert"
      >
        {{ list.failure.value }}
        <button
          type="button"
          @click="list.refresh"
        >
          重试
        </button>
      </p>
      <p v-else-if="!list.data.value?.items?.length">当前条件没有巡检任务。</p>
      <div
        v-else
        class="inspection-table"
      >
        <table>
          <thead>
            <tr>
              <th scope="col">来源计划</th>
              <th scope="col">时间窗口</th>
              <th scope="col">状态</th>
              <th scope="col">打卡 / 检查进度</th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="row in list.data.value.items"
              :key="row.id"
            >
              <td>
                <RouterLink
                  v-if="row.id"
                  :to="{ path: '/inspection/tasks/' + row.id, query: route.query }"
                  >{{ row.planName ?? "巡检任务" }}</RouterLink
                >
              </td>
              <td>
                {{ formatDateTime(row.windowStart, "—") }} 至
                {{ formatDateTime(row.windowEnd, "—") }}
              </td>
              <td>{{ row.status ? taskStates[row.status] : "—" }}</td>
              <td>
                {{ row.pointDone ?? "—" }} / {{ row.pointTotal ?? "—" }} 点 ·
                {{ row.itemDone ?? "—" }} / {{ row.itemTotal ?? "—" }} 项
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </PageList>
    <template v-else>
      <RouterLink
        :to="{ path: '/inspection/tasks', query: route.query }"
        class="inspection-back"
        >返回巡检任务列表</RouterLink
      >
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
            <strong>{{ task.status ? taskStates[task.status] : "状态暂不可用" }}</strong>
            <span>原计划版本 {{ task.planVersion ?? "—" }}</span>
            <span v-if="task.layer">{{ layers[task.layer] }}</span>
            <RouterLink
              v-if="planMenu && task.planId"
              :to="{ path: '/inspection/plans/' + task.planId }"
              >查看来源计划</RouterLink
            >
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
              >查询原路线的任务</RouterLink
            >
            <RouterLink
              v-if="task.execOrgId"
              :to="{ path: '/inspection/tasks', query: { team: task.execOrgId } }"
              >查询原班组的任务</RouterLink
            >
            <RouterLink
              v-if="task.execPostId"
              :to="{ path: '/inspection/tasks', query: { post: task.execPostId } }"
              >查询原岗位的任务</RouterLink
            >
          </nav>
          <p>原分派{{ task.execPostId ? "岗位" : "班组" }} · {{ assignee ?? "名称暂不可用" }}</p>
          <p v-if="task.startedAt || task.completedAt">
            开始 · {{ formatDateTime(task.startedAt, "—") }} / 完成 ·
            {{ formatDateTime(task.completedAt, "—") }}
          </p>
          <p v-if="task.withdrawnAt">
            撤回 · {{ formatDateTime(task.withdrawnAt) }} ·
            {{ task.withdrawReason ?? "未返回原因" }}
          </p>
          <p v-if="task.suspicious">服务端已标记为可疑任务。</p>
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
                · {{ point.status === "PENDING" ? "待打卡" : (point.status ?? "—") }}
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
    </template>
  </div>
</template>
