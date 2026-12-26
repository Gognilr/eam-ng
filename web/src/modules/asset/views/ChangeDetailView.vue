<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { useRoute } from "vue-router";
import { useQuery, useQueryClient } from "@tanstack/vue-query";
import { ApiError, errorMessage } from "@/api/problem";
import { cancelChange, executeChange, getChange, submitChange } from "@/api/asset";
import { localRegisteredRoute } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";
import { hasAvailableAction } from "@/utils/actions";
import { formatDateTime } from "@/utils/date-time";
import AssetBack from "../components/AssetBack.vue";
import AssetReadState from "../components/AssetReadState.vue";
import ChangeConfirmation from "../components/ChangeConfirmation.vue";
import EquipmentReplacement from "../components/EquipmentReplacement.vue";
import ScrapHistory from "../components/ScrapHistory.vue";
import { installationExecution } from "../installation-execution";
import { actionLabels, changeActionLabel, changeStates, changeTypes, describeCode, sealTarget, useAssetAccess, useStates, type ChangeAction } from "../presentation";

type Choice = { code: ChangeAction; version: number; id: string; equipmentId?: string; changeType?: string; installationKey?: string; sealTarget?: string };
const supported: ChangeAction[] = ["submit", "execute", "cancel"];
const auth = useAuthStore();
const cache = useQueryClient();
const route = useRoute();
const id = computed(() => String(route.params.id ?? ""));
const allowed = useAssetAccess("change");
const detail = useQuery({
  queryKey: computed(() => ["asset", "change", id.value] as const),
  queryFn: ({ queryKey: [, , key] }) => getChange(key),
  enabled: computed(() => allowed.value && !!id.value),
  refetchOnMount: "always",
});
const record = computed(() => allowed.value && detail.isSuccess.value && !detail.isPaused.value
  && !detail.isFetching.value && detail.data.value?.id === id.value ? detail.data.value : undefined);
const canViewEquipment = useAssetAccess("equipment");
const equipmentLink = computed(() => canViewEquipment.value && record.value?.equipmentId
  ? localRegisteredRoute("/asset/equipments/" + record.value.equipmentId) : undefined);
const choice = ref<Choice>();
const fieldErrors = ref<Record<string, string[]>>({});
const busy = ref(false);
const outcome = ref("");
const actionError = ref("");
const reloadRequired = ref(false);
let generation = 0;
let executeCheck: AbortController | undefined;

function dismiss(): void {
  choice.value = undefined;
  fieldErrors.value = {};
  actionError.value = "";
}
watch([id, () => auth.user], () => {
  generation++;
  executeCheck?.abort();
  dismiss();
  outcome.value = "";
  actionError.value = "";
  busy.value = false;
  reloadRequired.value = false;
}, { deep: true, flush: "sync" });

onBeforeUnmount(() => {
  generation++;
  executeCheck?.abort();
});

// B01 §4/Q-582：授权和可流转性来自实际可用动作；批准状态和完整快照只是交叉校验。
function offered(code: ChangeAction): boolean {
  const current = record.value;
  return !reloadRequired.value && !!current?.id && current.version !== undefined
    && Number.isInteger(current.version) && current.version >= 0
    && (code !== "execute" || (current.status === "APPROVED" && !!current.docNo
      && !!current.equipmentId && !!current.equipmentCode && (current.changeType === "SCRAP"
        || (auth.can("asset:change:execute")
          && (!!installationExecution(current) || !!sealTarget(current.changeType, current.statusAfter))))))
    && hasAvailableAction(current.availableActions, code);
}
const actions = computed(() => supported.filter(offered));

function confirmAction(code: ChangeAction): void {
  const current = record.value;
  if (busy.value || !current?.id || current.version === undefined || !offered(code)) return;
  actionError.value = "";
  outcome.value = "";
  choice.value = { code, id: current.id, version: current.version,
    equipmentId: current.equipmentId, changeType: current.changeType,
    installationKey: code === "execute" ? installationExecution(current)?.key : undefined,
    sealTarget: code === "execute" ? sealTarget(current.changeType, current.statusAfter) : undefined };
}

function stillOffered(action: Choice): boolean {
  const current = record.value;
  if (offered(action.code) && action.id === current?.id && action.version === current.version
    && action.equipmentId === current.equipmentId && action.changeType === current.changeType
    && (action.code !== "execute" || (action.installationKey === installationExecution(current)?.key
      && action.sealTarget === sealTarget(current.changeType, current.statusAfter)))) return true;
  changed();
  return false;
}

function changed(): void {
  dismiss();
  reloadRequired.value = true;
  actionError.value = "当前申请或可用操作已变化，请刷新后核对。";
}
watch(record, (current) => {
  if (current && choice.value && !busy.value) stillOffered(choice.value);
});

async function apply(note: string, executedAt: string): Promise<void> {
  const action = choice.value;
  if (!action || busy.value || !stillOffered(action)) return;
  if ((action.code === "cancel" || (action.code === "execute" && !action.installationKey)) && !note.trim()) return;
  if (action.code === "execute" && !executedAt) return;
  const started = generation;
  const actor = auth.user;
  busy.value = true;
  fieldErrors.value = {};
  actionError.value = "";
  try {
    if (action.installationKey || action.sealTarget) {
      const check = new AbortController();
      executeCheck = check;
      const fresh = await getChange(action.id, check.signal);
      if (started !== generation || actor !== auth.user || choice.value !== action) return;
      if (!stillOffered(action)) return;
      if (fresh.id !== action.id || fresh.version !== action.version || fresh.status !== "APPROVED"
          || fresh.docNo !== record.value?.docNo || fresh.equipmentCode !== record.value?.equipmentCode
          || fresh.equipmentId !== action.equipmentId || fresh.changeType !== action.changeType
          || installationExecution(fresh)?.key !== action.installationKey
          || sealTarget(fresh.changeType, fresh.statusAfter) !== action.sealTarget
          || !hasAvailableAction(fresh.availableActions, "execute")) {
        changed();
        return;
      }
    }
    const saved = action.code === "submit" ? await submitChange(action.id, action.version)
      : action.code === "cancel" ? await cancelChange(action.id, action.version, note)
        : await executeChange(action.id, action.version, executedAt, note);
    if (actor !== auth.user) return;
    if (started === generation) {
      dismiss();
      const finishedInstallation = installationExecution(saved);
      if (saved.id !== action.id || (action.code === "execute" && (saved.changeType !== action.changeType
        || saved.equipmentId !== action.equipmentId || !saved.executedAt || saved.status !== "DONE"
        || (action.installationKey && (finishedInstallation?.key !== action.installationKey
          || saved.version !== action.version + 1 || Date.parse(saved.executedAt) !== Date.parse(executedAt)))
        || (action.sealTarget && (saved.version !== action.version + 1
          || sealTarget(saved.changeType, saved.statusAfter) !== action.sealTarget))))) {
        reloadRequired.value = true;
        actionError.value = "未能核对办理结果，请刷新申请后查看，勿重复操作。";
      } else {
        outcome.value = action.code === "execute"
          ? "已" + (finishedInstallation?.label ?? changeActionLabel(action.code, action.changeType)) + "。"
          : "申请已" + actionLabels[action.code] + "。";
      }
    }
    await Promise.all([
      cache.invalidateQueries({ queryKey: ["asset"] }),
      cache.invalidateQueries({ queryKey: ["lifecycle", "todos"] }),
      cache.invalidateQueries({ queryKey: ["approval", "todo"] }),
      cache.invalidateQueries({ queryKey: ["notify", "messages"] }),
      ...(action.code === "execute" ? [
        cache.invalidateQueries({ queryKey: ["search"] }),
        cache.invalidateQueries({ queryKey: ["command-search"] }),
      ] : []),
    ]);
  } catch (error) {
    if (started !== generation) return;
    // hardcode-ok: HTTP 400/422 为请求及字段校验错误，此时可在原表单更正。
    if (error instanceof ApiError && (error.status === 400 || error.status === 422) && error.problem?.errors) {
      fieldErrors.value = error.problem.errors;
      actionError.value = errorMessage(error);
      return;
    }
    dismiss();
    reloadRequired.value = true;
    // 05 §6：ASSET-029/030/031 也是 409，必须保留真实业务原因。
    actionError.value = error instanceof ApiError && error.problem?.code === "COMMON-409-VERSION"
      ? "单据已被他人修改，请刷新申请后核对。"
      : error instanceof ApiError ? errorMessage(error) : "办理结果未确认，请刷新申请后查看，勿重复操作。";
  } finally {
    if (started === generation) {
      executeCheck = undefined;
      busy.value = false;
    }
  }
}

async function reload(): Promise<void> {
  dismiss();
  actionError.value = "";
  outcome.value = "";
  const started = generation;
  const response = await detail.refetch();
  if (started === generation && response.isSuccess) reloadRequired.value = false;
}
</script>

<template>
  <section
    class="tool-page"
    data-page-code="asset.change.detail"
  >
    <header class="tool-heading">
      <h1 class="page-heading">
        设备变动申请
      </h1>
      <div class="tool-toolbar">
        <el-button
          v-if="allowed && !choice"
          data-reload
          :disabled="busy || detail.isFetching.value"
          @click="reload"
        >
          刷新申请
        </el-button>
        <AssetBack kind="change" />
      </div>
    </header>
    <p
      v-if="outcome"
      role="status"
    >
      {{ outcome }}
    </p>
    <div
      v-if="actionError"
      class="tool-toolbar tool-error"
      role="alert"
    >
      {{ actionError }}
    </div>
    <AssetReadState
      :allowed="allowed"
      :loading="detail.isFetching.value"
      :paused="detail.isPaused.value"
      :error="detail.error.value"
      @retry="reload"
    >
      <article
        v-if="record && !reloadRequired"
        class="panel change-sheet"
      >
        <header class="tool-heading">
          <h2>
            <span class="font-mono">{{ record.docNo || '未提供单号' }}</span>
            {{ describeCode(changeTypes, record.changeType) }}
          </h2>
          <strong>{{ describeCode(changeStates, record.status) }}</strong>
        </header>
        <p class="page-note">
          申请时的设备信息 · {{ formatDateTime(record.createdAt, '未提供申请时间') }}
        </p>
        <router-link
          v-if="equipmentLink"
          :to="equipmentLink"
        >
          查看当前设备档案与履历
        </router-link>
        <dl>
          <div>
            <dt>设备编码</dt><dd class="font-mono">
              {{ record.equipmentCode || '未提供' }}
            </dd>
          </div>
          <div>
            <dt>设备名称</dt><dd>{{ record.equipmentName || '未提供' }}</dd>
          </div>
          <div>
            <dt>申请人</dt><dd>{{ record.applicantName || '未提供' }}</dd>
          </div>
          <div>
            <dt>计划日期</dt><dd class="font-mono">
              {{ record.plannedAt || '未指定' }}
            </dd>
          </div>
          <div>
            <dt>原使用状态</dt><dd>{{ describeCode(useStates, record.statusBefore) }}</dd>
          </div>
          <div v-if="record.changeType !== 'SCRAP' || record.statusAfter">
            <dt>拟变更使用状态</dt><dd>{{ describeCode(useStates, sealTarget(record.changeType, record.statusAfter) ?? record.statusAfter) }}</dd>
          </div>
          <div>
            <dt>申请版本</dt><dd class="font-mono">
              {{ record.version ?? '未提供' }}
            </dd>
          </div>
          <div>
            <dt>更新时间</dt><dd class="font-mono">
              {{ formatDateTime(record.updatedAt, '未提供') }}
            </dd>
          </div>
          <div v-if="record.executedAt">
            <dt>实际执行时间（北京时间）</dt><dd class="font-mono">
              {{ formatDateTime(record.executedAt) }}
            </dd>
          </div>
          <div
            v-if="record.fromLocationId"
            class="wide"
          >
            <dt>原位置标识</dt><dd class="font-mono">
              {{ record.fromLocationId }}
            </dd>
          </div>
          <div
            v-if="record.toLocationId"
            class="wide"
          >
            <dt>目标位置标识</dt><dd class="font-mono">
              {{ record.toLocationId }}
            </dd>
          </div>
          <div
            v-if="record.fromOwnerOrgId"
            class="wide"
          >
            <dt>原属地标识</dt><dd class="font-mono">
              {{ record.fromOwnerOrgId }}
            </dd>
          </div>
          <div
            v-if="record.toOwnerOrgId"
            class="wide"
          >
            <dt>目标属地标识</dt><dd class="font-mono">
              {{ record.toOwnerOrgId }}
            </dd>
          </div>
          <div class="wide">
            <dt>变动原因</dt><dd>{{ record.reason || '未提供' }}</dd>
          </div>
        </dl>
        <div
          v-if="hasAvailableAction(record.availableActions, 'replacement') && auth.can('asset:equipment:view') && auth.can('asset:location:view')"
          class="replacement"
        >
          <EquipmentReplacement
            :key="record.id + '/' + record.version"
            :change-id="record.id"
          />
        </div>
        <p
          v-if="record.changeType === 'UNSEAL' && hasAvailableAction(record.availableActions, 'execute')
            && auth.can('asset:change:execute') && !sealTarget(record.changeType, record.statusAfter)"
          class="tool-error"
          role="status"
        >
          当前申请没有有效的启封目标，无法在此执行。
        </p>
        <ChangeConfirmation
          v-if="choice"
          :action="choice.code"
          :record="record"
          :busy="busy"
          :fields="fieldErrors"
          @apply="apply"
          @dismiss="dismiss"
        />
        <div
          v-else-if="actions.length"
          class="tool-toolbar"
        >
          <button
            v-for="action in actions"
            :key="action"
            type="button"
            :class="action === 'submit' ? 'primary' : 'danger'"
            :data-action="action"
            :disabled="busy"
            @click="confirmAction(action)"
          >
            {{ action === 'execute' ? installationExecution(record)?.label ?? changeActionLabel(action, record.changeType) : actionLabels[action] }}
          </button>
        </div>
        <p
          v-else
          class="page-note"
        >
          当前没有可办理的操作。若审批进度已变化，请刷新申请。
        </p>
        <ScrapHistory
          v-if="(record.changeType === 'SCRAP' || installationExecution(record)
            || record.changeType === 'SEAL' || record.changeType === 'UNSEAL') && record.id"
          :id="record.id"
          :key="record.id"
        />
      </article>
      <p
        v-else-if="!reloadRequired"
        role="alert"
      >
        未取得匹配的变动申请，请返回后重新选择。
      </p>
    </AssetReadState>
  </section>
</template>

<style scoped>
.change-sheet { padding: 18px; }
h2 { margin: 0; font: 700 20px/1.4 var(--font-heading); overflow-wrap: anywhere; }
dl { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 215px), 1fr)); gap: 14px; margin: 16px 0; padding: 16px 0; border-block: 1px solid var(--c-line); }
dt { color: var(--c-text-2); font-size: 12px; }
dd { margin: 4px 0 0; white-space: pre-wrap; overflow-wrap: anywhere; }
.wide { grid-column: 1 / -1; }
button { background: transparent; border: 1px solid var(--c-line-strong); border-radius: 3px; color: var(--c-text); padding: 7px 14px; cursor: pointer; }
.primary { background: var(--c-ink); border-color: var(--c-ink); color: #fff; }
button.danger { color: var(--c-alarm); border-color: var(--c-alarm); background: transparent; }
button:disabled { cursor: wait; opacity: .7; }
</style>
