<script setup lang="ts">
import { computed, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import { inspection, type InspectionSchema as S } from "@/api/inspection";
import { errorMessage } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";
import { flattenMenuTree } from "@/app/router";
import { formatDateTime } from "@/utils/date-time";
import PlanEditor from "../components/PlanEditor.vue";
import { frequencies, layers, targetKinds } from "../labels";
import { planWrite, unitPlanAction, type Pending, type UnitAction } from "../plan-input";
import {
  actionsInclude,
  pageSize,
  useInspectionRead,
  useInspectionWrite,
  validVersion,
} from "../requests";

type Action = "pause" | "resume" | UnitAction;
const actionLabels: Record<Action, string> = {
  pause: "暂停此计划",
  resume: "恢复此计划",
  "pause-by-unit": "暂停整装置",
  "resume-by-unit": "恢复整装置",
};

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();
const id = computed(() => (typeof route.params.id === "string" ? route.params.id : undefined));
const editing = ref(!id.value);
const action = ref<Action>();
const reason = ref("");
const validation = ref("");
const notice = ref("");
const { data, failure, busy, refresh } = useInspectionRead(() => id.value, inspection.plan);
const definition = computed(() => data.value?.definition);
const canTasks = computed(
  () =>
    auth.can("inspection:task:view") &&
    flattenMenuTree(auth.user?.menus).some((menu) => menu.routePath === "/inspection/tasks"),
);
const unitAction = computed(() =>
  action.value === "pause-by-unit" || action.value === "resume-by-unit" ? action.value : undefined,
);
const orgs = useInspectionRead(
  () => (definition.value ? true : undefined),
  (_, signal) => inspection.orgs(signal),
  false,
);
const posts = useInspectionRead(() => definition.value?.execPostOrgId, inspection.posts, false);
const unit = useInspectionRead(() => definition.value?.unitId, inspection.location, false);
const execName = computed(() =>
  definition.value?.execPostId
    ? posts.data.value?.find((post) => post.id === definition.value?.execPostId)?.name
    : orgs.data.value?.find((org) => org.id === definition.value?.execOrgId)?.name,
);
const operation = useInspectionWrite();
const { busy: saving, conflict, failure: saveFailure, missing } = operation;
const available = computed(() =>
  Object.keys(actionLabels).filter((value): value is Action => actionsInclude(data.value, value)),
);
const affected = useInspectionRead(
  () =>
    unitAction.value && definition.value?.unitId ? { unitId: definition.value.unitId } : undefined,
  async ({ unitId }, signal): Promise<S["PlanView"][]> => {
    const first = await inspection.plans({ unitId, page: 1, size: pageSize }, signal);
    if (typeof first.total !== "number" || !first.items) throw new Error("未能核对装置计划清单。");
    const all = [...first.items];
    for (let page = 2; (page - 1) * pageSize < first.total; page += 1) {
      const response = await inspection.plans({ unitId, page, size: pageSize }, signal);
      if (!response.items || response.total !== first.total)
        throw new Error("装置计划清单已变化，请重新读取。");
      all.push(...response.items);
    }
    if (all.length !== first.total) throw new Error("装置计划清单不完整，请重新读取。");
    return all;
  },
);
const eligible = computed(
  () =>
    !!affected.data.value?.length &&
    affected.data.value.every((plan) => unitAction.value && actionsInclude(plan, unitAction.value)),
);

function clear() {
  editing.value = !id.value;
  action.value = undefined;
  reason.value = validation.value = "";
  operation.reset();
}

function reload() {
  clear();
  refresh();
}

function accept(message: string) {
  clear();
  notice.value = message;
  refresh();
}

function save(definition: S["PlanDefinition"], pending: Pending | undefined) {
  const planId = id.value;
  const version = data.value?.version;
  if (planId && (!actionsInclude(data.value, "edit") || !validVersion(version))) return;
  try {
    const body = planWrite(definition, version, pending);
    validation.value = "";
    void operation.submit(
      [planId, body],
      (key, signal) => inspection.savePlan(planId, body, key, signal),
      (result) => {
        if (!planId && result.id)
          void router.replace({ path: "/inspection/plans/" + result.id, query: route.query });
        else accept("计划已保存。");
      },
    );
  } catch (error) {
    validation.value = errorMessage(error);
  }
}

function prepare(value: Action) {
  if (!actionsInclude(data.value, value)) return;
  clear();
  notice.value = "";
  action.value = value;
}

function confirm() {
  const value = action.value;
  const plan = data.value;
  if (!value || !plan || !actionsInclude(plan, value) || !plan.id || !validVersion(plan.version))
    return;
  validation.value = "";
  if ((value === "pause" || value === "pause-by-unit") && !reason.value.trim()) {
    validation.value = "请填写暂停原因。";
    return;
  }
  if (value === "pause" || value === "resume") {
    const planId = plan.id;
    const body = { version: plan.version, reason: reason.value.trim() || undefined };
    void operation.submit(
      [value, body],
      (key, signal) => inspection.planAction(planId, value, body, key, signal),
      () => accept("计划状态已更新。"),
    );
    return;
  }
  if (!plan.definition?.unitId || !eligible.value || !affected.data.value) return;
  try {
    const body = unitPlanAction(plan.definition.unitId, affected.data.value, value, reason.value);
    void operation.submit(
      [value, body],
      (key, signal) => inspection.unitAction(value, body, key, signal),
      (plans) => {
        accept(`装置操作已完成，服务器返回 ${plans.length} 项计划。`);
      },
    );
  } catch (error) {
    validation.value = errorMessage(error);
  }
}
</script>

<template>
  <div class="inspection-stack">
    <RouterLink
      :to="{ path: '/inspection/plans', query: route.query }"
      class="inspection-back"
    >
      返回巡检计划列表
    </RouterLink>
    <section class="inspection-panel">
      <h1>{{ id ? ((missing ? undefined : definition?.name) ?? "巡检计划") : "新增巡检计划" }}</h1>
      <p
        v-if="notice"
        role="status"
      >
        {{ notice }}
      </p>
      <p
        v-if="busy"
        role="status"
      >
        正在读取计划原件…
      </p>
      <p
        v-else-if="failure"
        role="alert"
      >
        {{ failure }}
        <button
          type="button"
          @click="reload"
        >
          重新读取
        </button>
      </p>
      <template v-else-if="editing && !missing">
        <fieldset :disabled="saving || conflict">
          <PlanEditor
            :original="data"
            @save="save"
          />
        </fieldset>
        <button
          v-if="id"
          type="button"
          :disabled="saving"
          @click="clear"
        >
          取消编辑
        </button>
      </template>
      <template v-else-if="data && definition && !missing">
        <div class="inspection-line">
          <span>{{ definition.code }}</span><span>版本 {{ data.version }}</span><span>{{ definition.enabled ? "启用" : "停用" }}</span>
          <span v-if="data.paused">单计划暂停</span><span v-if="data.unitPaused">装置暂停</span>
        </div>
        <p v-if="definition.unitId">
          装置 · {{ unit.data.value?.name ?? "名称暂不可用" }}
        </p>
        <p v-if="data.pauseReason">
          计划暂停原因 · {{ data.pauseReason }}
        </p>
        <p v-if="data.unitPauseReason">
          装置暂停原因 · {{ data.unitPauseReason }}
        </p>
        <p>
          {{ targetKinds[definition.targetKind] }} · {{ data.targetName }} · 版本
          {{ definition.targetVersion }} · {{ layers[definition.layer] }}
        </p>
        <p>
          执行{{ definition.execPostId ? "岗位" : "作业组" }} · {{ execName ?? "名称暂不可用" }} ·
          {{ definition.nfcRequired ? "要求 NFC" : "未要求 NFC" }}
        </p>
        <p>
          {{ frequencies[definition.frequency.kind] }} · 时间窗 {{ definition.windowMinutes }} 分钟
          <span v-if="definition.frequency.anchor"> · 起点 {{ definition.frequency.anchor }}</span>
          <span v-if="definition.frequency.hours">
            · 间隔 {{ definition.frequency.hours }} 小时</span>
          <span v-if="definition.frequency.dayOfWeek">
            · 周内第 {{ definition.frequency.dayOfWeek }} 天</span>
          <span v-if="definition.frequency.dayOfMonth">
            · 月内第 {{ definition.frequency.dayOfMonth }} 天</span>
          <span v-if="definition.frequency.times">
            · {{ definition.frequency.times.join("、") }}</span>
          <span v-if="definition.frequency.shiftOffsetsMinutes">
            · 班首后 {{ definition.frequency.shiftOffsetsMinutes.join("、") }} 分钟</span>
          <span v-if="definition.frequency.event">
            · {{ definition.frequency.event === "AFTER_START" ? "开车后" : "停车前" }}</span>
        </p>
        <p v-if="definition.frequency.kind === 'EVENT'">
          装置开停车登记窗口当前缺少已接入的来源。
        </p>
        <p>
          {{ definition.validFrom }} 起 ·
          {{ definition.validTo ? "截至 " + definition.validTo : "未设截止日期" }} · 未开始任务
          {{ data.pendingCount ?? "—" }}
        </p>
        <p v-if="data.keepThrough">
          已保留旧计划窗口至 {{ formatDateTime(data.keepThrough) }}
        </p>
        <div class="inspection-line">
          <button
            v-if="actionsInclude(data, 'edit') && validVersion(data.version)"
            type="button"
            :disabled="saving || !!action"
            @click="
              editing = true;
              notice = '';
              operation.reset();
            "
          >
            编辑计划
          </button>
          <button
            v-for="value in available"
            :key="value"
            type="button"
            :disabled="saving || !!action || !validVersion(data.version)"
            @click="prepare(value)"
          >
            {{ actionLabels[value] }}
          </button>
          <RouterLink
            v-if="canTasks && id"
            :to="{ path: '/inspection/tasks', query: { plan: id } }"
          >
            查询该计划的任务
          </RouterLink>
        </div>
        <form
          v-if="action"
          class="inspection-stack"
          @submit.prevent="confirm"
        >
          <fieldset
            :disabled="saving || conflict"
            class="inspection-stack"
          >
            <legend>{{ actionLabels[action] }}</legend>
            <p v-if="action === 'pause' || action === 'pause-by-unit'">
              暂停将撤回符合条件的未开始任务。执行中和已结束任务保留。
            </p>
            <p v-else-if="unitAction">
              恢复装置排程，保留单独暂停的计划。
            </p>
            <template v-if="unitAction">
              <p
                v-if="affected.busy.value"
                role="status"
              >
                正在读取装置内计划及版本…
              </p>
              <p
                v-else-if="affected.failure.value"
                role="alert"
              >
                {{ affected.failure.value }}
                <button
                  type="button"
                  @click="affected.refresh"
                >
                  重试
                </button>
              </p>
              <template v-else>
                <p
                  v-if="!eligible"
                  role="alert"
                >
                  装置计划为空或其中存在当前不可用的动作。
                </p>
                <ul v-if="affected.data.value?.length">
                  <li
                    v-for="row in affected.data.value"
                    :key="row.id"
                  >
                    {{ row.definition?.name }} · 版本 {{ row.version }} · 未开始
                    {{ row.pendingCount ?? "—" }}
                  </li>
                </ul>
              </template>
            </template>
            <label>原因
              <textarea
                v-model.trim="reason"
                maxlength="200"
                :required="action === 'pause' || action === 'pause-by-unit'"
              />
            </label>
            <button
              type="submit"
              class="inspection-primary"
              :disabled="!!unitAction && !eligible"
            >
              确认{{ actionLabels[action] }}
            </button>
          </fieldset>
          <button
            type="button"
            :disabled="saving"
            @click="clear"
          >
            取消
          </button>
        </form>
      </template>
      <p
        v-if="validation || saveFailure"
        role="alert"
      >
        {{ validation || saveFailure }}
      </p>
      <button
        v-if="conflict"
        type="button"
        @click="reload"
      >
        刷新原计划和可用动作
      </button>
    </section>
  </div>
</template>
