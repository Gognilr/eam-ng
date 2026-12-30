<script setup lang="ts">
import { computed, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import { useAuthStore } from "@/app/stores/auth";
import { flattenMenuTree } from "@/app/router";
import PageList from "@/components/PageList/PageList.vue";
import { inspection, type StatisticsQuery, type TaskQuery } from "@/api/inspection";
import { formatDateTime } from "@/utils/date-time";
import ReferencePicker from "../components/ReferencePicker.vue";
import { factoryDayRange } from "../execution-facts";
import { taskStates } from "../labels";
import { queryPage, queryText } from "../navigation";
import { named, type Choice } from "../references";
import { pageSize, useInspectionRead } from "../requests";

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();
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
const filterUnit = computed(() => queryText(route.query, "unit"));
const filterTeam = computed(() => queryText(route.query, "team"));
const filterPost = computed(() => queryText(route.query, "post"));
const filterRoute = computed(() => queryText(route.query, "route"));
const filterFrom = computed(() => queryText(route.query, "from"));
const filterTo = computed(() => queryText(route.query, "to"));
const filterStatus = computed(() => taskStatus(queryText(route.query, "status")));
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
  (): TaskQuery => ({
    page: page.value,
    size: pageSize,
    planId: plan.value || undefined,
    unitId: filterUnit.value || undefined,
    execOrgId: filterTeam.value || undefined,
    execPostId: filterPost.value || undefined,
    routeId: filterRoute.value || undefined,
    status: filterStatus.value,
    from: filterFrom.value || undefined,
    to: filterTo.value || undefined,
  }),
  inspection.tasks,
);
const summaryQuery = computed((): StatisticsQuery | undefined => {
  const dates = factoryDayRange(filterFrom.value, filterTo.value);
  if (!dates) return;
  return {
    ...dates,
    planId: plan.value || undefined,
    unitId: filterUnit.value || undefined,
    status: filterStatus.value,
    execOrgId: filterTeam.value || undefined,
    execPostId: filterPost.value || undefined,
    routeId: filterRoute.value || undefined,
  };
});
const summary = useInspectionRead(() => summaryQuery.value, inspection.statistics);
const metrics = {
  scheduled: "排定任务（扣除撤回）",
  completed: "已收件交单",
  completedLate: "超时完成",
  originallyMissed: "原判漏检",
  missedPoints: "漏点",
  missedItems: "缺项",
  abnormalTags: "标签异常",
  suspectTimes: "时钟存疑",
  delayedUploads: "迟到同步",
} as const;

function refresh() {
  list.refresh();
  summary.refresh();
}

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
      title="作业组巡检进度"
      :page="page"
      :page-size="pageSize"
      :total="list.data.value?.total ?? 0"
      @page-change="router.replace({ query: { ...route.query, page: $event } })"
    >
      <template #toolbar>
        <button
          type="button"
          @click="refresh"
        >
          刷新进度
        </button>
      </template>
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
            >
              返回该计划
            </RouterLink>
          </p>
          <div class="inspection-line">
            <label>窗口起始日从
              <input
                v-model="from"
                type="date"
              ></label>
            <label>至
              <input
                v-model="to"
                type="date"
                :min="from || undefined"
              ></label>
            <label>任务状态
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
            <div
              v-else
              class="inspection-line"
            >
              <span v-if="routeTarget">当前按任务原路线查询。</span>
              <span v-else>可从获权任务原版按其路线继续查询。</span>
              <button
                v-if="routeTarget"
                type="button"
                @click="routeTarget = undefined"
              >
                清除路线
              </button>
            </div>
            <ReferencePicker
              kind="team"
              caption="作业组"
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
            <button type="submit">
              查询
            </button>
            <button
              type="button"
              @click="apply(true)"
            >
              重置
            </button>
          </div>
        </form>
      </template>
      <section
        class="inspection-stack"
        aria-label="作业组汇总"
      >
        <p>进度来自服务器已接收的数据。终端待同步数量暂不可见。</p>
        <p
          v-if="summary.busy.value"
          role="status"
        >
          正在读取作业组汇总…
        </p>
        <p
          v-else-if="summary.failure.value"
          role="alert"
        >
          {{ summary.failure.value }}
          <button
            type="button"
            @click="summary.refresh"
          >
            重试汇总
          </button>
        </p>
        <dl
          v-else-if="summary.data.value"
          class="inspection-facts"
        >
          <div
            v-for="(label, key) in metrics"
            :key="key"
          >
            <dt>{{ label }}</dt>
            <dd>{{ summary.data.value[key] ?? "未确认" }}</dd>
          </div>
        </dl>
        <p
          v-else
          class="inspection-muted"
        >
          选择完整日期范围查看汇总。
        </p>
      </section>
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
      <p v-else-if="!list.data.value?.items?.length">
        当前条件没有巡检任务。
      </p>
      <div
        v-else
        class="inspection-table"
      >
        <table>
          <thead>
            <tr>
              <th scope="col">
                来源计划
              </th>
              <th scope="col">
                时间窗口
              </th>
              <th scope="col">
                状态
              </th>
              <th scope="col">
                打卡 / 检查进度
              </th>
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
                >
                  {{ row.planName ?? "巡检任务" }}
                </RouterLink>
              </td>
              <td>
                <span v-if="row.shift">班次 {{ row.shift.code }} 至 {{ formatDateTime(row.shift.end) }}<br></span>
                {{ formatDateTime(row.windowStart, "—") }} 至
                {{ formatDateTime(row.windowEnd, "—") }}
              </td>
              <td>
                {{ row.status ? (taskStates[row.status] ?? "未确认") : "未确认" }}
                <span v-if="row.suspicious"> · 可疑</span>
              </td>
              <td>
                {{ row.pointDone ?? "—" }} / {{ row.pointTotal ?? "—" }} 点 ·
                {{ row.itemDone ?? "—" }} / {{ row.itemTotal ?? "—" }} 项
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </PageList>
  </div>
</template>
