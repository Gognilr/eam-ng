<script setup lang="ts">
import { computed, ref, shallowRef, watch } from "vue";
import { useRoute } from "vue-router";
import { useQuery, useQueryClient } from "@tanstack/vue-query";
import { assetPageSize } from "@/api/asset";
import { readRunEventPage, type RunEvent, type RuntimePeriod } from "@/api/asset-run-events";
import { useAuthStore } from "@/app/stores/auth";
import { hasAvailableAction } from "@/utils/actions";
import { formatDateTime } from "@/utils/date-time";
import AssetBack from "../components/AssetBack.vue";
import AssetReadState from "../components/AssetReadState.vue";
import RunEventActions from "../components/RunEventActions.vue";
import { assetUuid } from "../history-display";
import { currentTag, useAssetAccess } from "../presentation";
import { plantTime } from "../run-event-time";

const route = useRoute();
const auth = useAuthStore();
const cache = useQueryClient();
const actions = ref<InstanceType<typeof RunEventActions>>();
const id = computed(() => assetUuid(route.params.id) ?? "");
const historicalLink = computed(() => route.query.installationId !== undefined);
const allowed = useAssetAccess("equipment");
const mayRead = computed(() => allowed.value && !!id.value && !historicalLink.value);
const mayWrite = computed(() => mayRead.value && !!assetUuid(auth.user?.id) && auth.can("asset:run-event:record"));
const sessionRevision = ref(0);
const page = ref(1);
watch(() => auth.user, () => {
  sessionRevision.value++;
  page.value = 1;
}, { deep: true, flush: "sync" });
watch(id, () => { page.value = 1; }, { flush: "sync" });

const openedAt = new Date();
const fromInput = ref(formatDateTime(openedAt.toISOString()).slice(0, 7) + "-01T00:00");
const toInput = ref("");
const fixedEnd = ref(false);
const period = shallowRef<RuntimePeriod>({
  from: plantTime(fromInput.value) ?? openedAt.toISOString(),
  to: openedAt.toISOString(),
});
const periodError = ref("");
const query = useQuery({
  queryKey: computed(() => ["asset", "run-events", id.value, sessionRevision.value, period.value, page.value] as const),
  queryFn: async ({ queryKey: [, , equipmentId, revision, range, requestedPage], signal }) => ({
    snapshot: await readRunEventPage(equipmentId, range, requestedPage, signal),
    revision, range, requestedPage,
  }),
  enabled: mayRead,
  staleTime: 0,
  gcTime: 0,
  retry: false,
});
const view = computed(() => {
  if (!mayRead.value || !query.isSuccess.value || query.isFetching.value || query.isPaused.value) return undefined;
  const result = query.data.value;
  if (result?.snapshot.equipment.id === id.value && result.revision === sessionRevision.value
    && result.range.from === period.value.from && result.range.to === period.value.to
    && result.requestedPage === page.value) return result.snapshot;
  return undefined;
});

function searchPeriod() {
  const from = plantTime(fromInput.value);
  const to = toInput.value ? plantTime(toInput.value) : new Date().toISOString();
  if (!from || !to || Date.parse(from) >= Date.parse(to)) {
    periodError.value = "请填写有效的统计区间，开始时刻须早于截止时刻。";
    return;
  }
  periodError.value = "";
  fixedEnd.value = !!toInput.value;
  if (period.value.from === from && period.value.to === to) void query.refetch();
  else period.value = { from, to };
}

function refresh() {
  if (!mayRead.value) return;
  const now = new Date().toISOString();
  if (!fixedEnd.value && now !== period.value.to) period.value = { ...period.value, to: now };
  else void query.refetch();
}

function refreshAfterWrite() {
  // 返回档案或台账时按原查询重新读取，保留已有筛选与返回定位。
  void cache.invalidateQueries({ queryKey: ["asset", "equipment", id.value], refetchType: "none" });
  void cache.invalidateQueries({ queryKey: ["asset", "list", "equipment"], refetchType: "none" });
  refresh();
}

function actionOffered(code: string) {
  return mayWrite.value && hasAvailableAction(view.value?.runtime.availableActions, code);
}

function canVoid(row: RunEvent) {
  return mayWrite.value && !!assetUuid(row.id) && hasAvailableAction(row.availableActions, "void");
}

const sources: Record<RunEvent["source"], string> = {
  MANUAL: "人工登记", INSPECTION: "巡检", SWITCH_TASK: "切换任务", IMPORT: "导入", INFERRED: "推断",
};
</script>

<template>
  <section
    class="tool-page"
    data-page-code="asset.run-event.list"
  >
    <header class="tool-heading">
      <h1 class="page-heading">
        运行记录
      </h1>
      <AssetBack kind="equipment" />
    </header>
    <p
      v-if="historicalLink && allowed"
      role="alert"
    >
      运行记录按实物查看。请从当前实物档案进入。
    </p>
    <form
      v-if="mayRead"
      class="tool-toolbar runtime-filter"
      @submit.prevent="searchPeriod"
    >
      <label>
        统计开始
        <input
          v-model="fromInput"
          type="datetime-local"
          step="1"
          required
        >
      </label>
      <label>
        统计截止
        <input
          v-model="toInput"
          type="datetime-local"
          step="1"
        >
      </label>
      <el-button
        type="primary"
        native-type="submit"
      >
        查询统计
      </el-button>
      <el-button @click="refresh">
        刷新原件与统计
      </el-button>
      <small>北京时间（UTC+08:00）。截止留空时，查询或刷新会更新截止时刻。</small>
    </form>
    <p
      v-if="mayRead && periodError"
      role="alert"
    >
      {{ periodError }}
    </p>
    <RunEventActions
      ref="actions"
      :equipment-id="id"
      :view="view"
      :allowed="mayRead"
      @refresh="refreshAfterWrite"
    />
    <AssetReadState
      v-if="!historicalLink || !allowed"
      :allowed="allowed"
      :loading="query.isFetching.value"
      :paused="query.isPaused.value"
      :error="query.error.value"
      @retry="refresh"
    >
      <p
        v-if="!view"
        role="alert"
      >
        未取得匹配的运行记录，请返回档案重新选择实物。
      </p>
      <template v-else>
        <section
          class="panel runtime-panel"
          aria-labelledby="runtime-title"
        >
          <header class="tool-heading">
            <div>
              <h2 id="runtime-title">
                {{ view.equipment.name || '所选实物' }}
              </h2>
              <p class="runtime-note">
                实物编码 <strong class="font-mono">{{ view.equipment.equipCode || '未提供' }}</strong>
                · 当前位号 {{ currentTag(view.equipment) }}
              </p>
            </div>
            <div class="tool-toolbar">
              <el-button
                v-if="actionOffered('start')"
                :disabled="actions?.blocked"
                @click="actions?.openRecord('START')"
              >
                登记启动
              </el-button>
              <el-button
                v-if="actionOffered('stop')"
                :disabled="actions?.blocked"
                @click="actions?.openRecord('STOP')"
              >
                登记停止
              </el-button>
            </div>
          </header>
          <p>
            统计区间
            <time :datetime="view.runtime.from">{{ formatDateTime(view.runtime.from) }}</time>
            至 <time :datetime="view.runtime.to">{{ formatDateTime(view.runtime.to) }}</time>（含开始、截止不含）
          </p>
          <dl class="runtime-totals">
            <div><dt>区间运行</dt><dd>{{ view.runtime.runHours }} 小时</dd></div>
            <div><dt>区间启动</dt><dd>{{ view.runtime.startCount }} 次</dd></div>
            <div><dt>截至统计时刻累计</dt><dd>{{ view.runtime.cumulativeHours }} 小时</dd></div>
            <div>
              <dt>截止时刻启停记录</dt>
              <dd>{{ view.runtime.needsReview ? '待核对' : view.runtime.running ? '运行区间未结束' : '无进行中的运行区间' }}</dd>
            </div>
          </dl>
          <p
            v-if="view.runtime.needsReview"
            class="tool-error"
            role="status"
          >
            启停顺序存在缺口。歧义时段未计入，请核对原件后使用统计结果。
          </p>
          <h3>运行分段</h3>
          <div class="runtime-table">
            <table>
              <thead><tr><th>启动原件</th><th>停止或冲突原件</th><th>本区间计时</th></tr></thead>
              <tbody>
                <tr
                  v-for="part in view.runtime.segments"
                  :key="part.startId"
                >
                  <td>{{ formatDateTime(part.start) }}<br><small>{{ part.startId }}</small></td>
                  <td v-if="part.conflict">
                    连续启动 · {{ formatDateTime(part.conflict) }}<br><small>{{ part.conflictId }}</small>
                  </td>
                  <td v-else>
                    {{ part.stop ? formatDateTime(part.stop) : "尚未停止" }}<br><small>{{ part.stopId }}</small>
                  </td>
                  <td>{{ part.conflict ? "断点待核，未计时" : formatDateTime(part.from) + " 至 " + formatDateTime(part.to) }}</td>
                </tr>
              </tbody>
            </table>
          </div>
          <div class="runtime-breakdown">
            <section>
              <h3>按日汇总</h3>
              <table
                v-if="view.runtime.days.length"
                aria-label="按日汇总"
              >
                <thead>
                  <tr>
                    <th scope="col">
                      日期
                    </th><th scope="col">
                      运行小时
                    </th><th scope="col">
                      启动次数
                    </th>
                  </tr>
                </thead>
                <tbody>
                  <tr
                    v-for="day in view.runtime.days"
                    :key="day.day"
                  >
                    <td>{{ day.day }}</td><td>{{ day.runHours }}</td><td>{{ day.startCount }}</td>
                  </tr>
                </tbody>
              </table>
              <p v-else>
                该区间无日汇总。
              </p>
            </section>
            <section>
              <h3>按月汇总</h3>
              <table
                v-if="view.runtime.months.length"
                aria-label="按月汇总"
              >
                <thead>
                  <tr>
                    <th scope="col">
                      月份
                    </th><th scope="col">
                      运行小时
                    </th><th scope="col">
                      启动次数
                    </th>
                  </tr>
                </thead>
                <tbody>
                  <tr
                    v-for="month in view.runtime.months"
                    :key="month.month"
                  >
                    <td>{{ month.month }}</td><td>{{ month.runHours }}</td><td>{{ month.startCount }}</td>
                  </tr>
                </tbody>
              </table>
              <p v-else>
                该区间无月汇总。
              </p>
            </section>
          </div>
        </section>
        <section
          class="panel runtime-panel"
          aria-labelledby="events-title"
        >
          <h2 id="events-title">
            启停原件
          </h2>
          <p class="runtime-note">
            按所选实物列出全部启停记录，包括作废及补记。
          </p>
          <div
            v-if="view.items.length"
            class="runtime-table"
          >
            <table aria-label="启停原件">
              <thead>
                <tr>
                  <th scope="col">
                    发生时刻
                  </th><th scope="col">
                    事件
                  </th><th scope="col">
                    来源
                  </th>
                  <th scope="col">
                    登记时刻
                  </th><th scope="col">
                    备注
                  </th><th scope="col">
                    作废记录
                  </th><th scope="col">
                    操作
                  </th>
                </tr>
              </thead>
              <tbody>
                <tr
                  v-for="row in view.items"
                  :key="row.id"
                >
                  <td>
                    <time
                      :datetime="row.occurredAt"
                      :title="row.occurredAt"
                    >{{ formatDateTime(row.occurredAt) }}</time>
                  </td>
                  <td>{{ row.eventType === 'START' ? '启动' : '停止' }}</td>
                  <td>{{ sources[row.source] }}</td>
                  <td>
                    <time
                      :datetime="row.recordedAt"
                      :title="row.recordedAt"
                    >{{ formatDateTime(row.recordedAt) }}</time>
                  </td>
                  <td>{{ row.remark || '—' }}</td>
                  <td>
                    <template v-if="row.voided">
                      <strong>已作废</strong>
                      <time
                        v-if="row.voidedAt"
                        :datetime="row.voidedAt"
                      >{{ formatDateTime(row.voidedAt) }}</time>
                      <div>{{ row.voidReason || '原因未提供' }}</div>
                    </template>
                    <span v-else>—</span>
                  </td>
                  <td>
                    <el-button
                      v-if="canVoid(row)"
                      link
                      type="danger"
                      :disabled="actions?.blocked"
                      @click="actions?.openVoid(row)"
                    >
                      作废记录
                    </el-button>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
          <p v-else>
            {{ view.total ? '本页无启停记录，可返回前页。' : '该实物暂无启停记录。' }}
          </p>
          <el-pagination
            v-if="view.total > assetPageSize || page > 1"
            :current-page="page"
            :page-size="assetPageSize"
            :total="view.total"
            layout="prev, pager, next"
            @update:current-page="page = $event"
          />
        </section>
      </template>
    </AssetReadState>
  </section>
</template>

<style scoped>
.runtime-filter { align-items: end; }
.runtime-filter label { display: grid; gap: 5px; }
.runtime-filter input { padding: 6px 8px; border: 1px solid var(--c-line-strong); background: var(--c-surface); color: var(--c-text); }
.runtime-filter small, .runtime-note { color: var(--c-text-2); }
.runtime-panel { padding: 16px 18px; }
.runtime-panel h2, .runtime-panel h3 { margin: 0 0 8px; }
.runtime-totals, .runtime-breakdown {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(100%, 250px), 1fr));
  gap: 14px 24px;
}
.runtime-totals { border-block: 1px solid var(--c-line); padding-block: 12px; }
.runtime-totals dt { color: var(--c-text-2); }
.runtime-totals dd { margin: 4px 0 0; font-weight: 700; }
.runtime-table { overflow-x: auto; }
table { width: 100%; border-collapse: collapse; }
th, td { text-align: left; padding: 8px 10px; border-bottom: 1px solid var(--c-line); vertical-align: top; }
th { background: var(--c-surface-2); white-space: nowrap; }
td { overflow-wrap: anywhere; }
time { font-family: var(--font-mono); white-space: nowrap; }
td strong + time { margin-left: 6px; }
.el-pagination { margin-top: 12px; }
</style>
