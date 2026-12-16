<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useRoute } from "vue-router";
import { useQuery, useQueryClient } from "@tanstack/vue-query";
import { ApiError, errorMessage } from "@/api/problem";
import { cancelChange, getChange, submitChange } from "@/api/asset";
import { useAuthStore } from "@/app/stores/auth";
import { hasAvailableAction } from "@/utils/actions";
import { formatDateTime } from "@/utils/date-time";
import AssetBack from "../components/AssetBack.vue";
import AssetReadState from "../components/AssetReadState.vue";
import { changeStates, changeTypes, describeCode, useAssetAccess, useStates } from "../presentation";

type ApplicantAction = "submit" | "cancel";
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
const choice = ref<{ code: ApplicantAction; version: number; id: string }>();
const reason = ref("");
const busy = ref(false);
const outcome = ref("");
const actionError = ref("");
const reloadRequired = ref(false);
let generation = 0;

function dismiss(): void {
  choice.value = undefined;
  reason.value = "";
}
watch([id, () => auth.user], () => {
  generation++;
  dismiss();
  outcome.value = "";
  actionError.value = "";
  busy.value = false;
  reloadRequired.value = false;
}, { deep: true, flush: "sync" });

function offered(code: ApplicantAction): boolean {
  const current = record.value;
  return !reloadRequired.value && !!current?.id && current.version !== undefined
    && hasAvailableAction(current.availableActions, code);
}

function confirmAction(code: ApplicantAction): void {
  const current = record.value;
  if (busy.value || !current?.id || current.version === undefined || !offered(code)) return;
  actionError.value = "";
  outcome.value = "";
  choice.value = { code, id: current.id, version: current.version };
}

async function apply(): Promise<void> {
  const action = choice.value;
  if (!action || busy.value) return;
  if (!offered(action.code) || action.id !== record.value?.id || action.version !== record.value.version) {
    dismiss();
    reloadRequired.value = true;
    actionError.value = "当前申请或可用操作已变化，请刷新后核对。";
    return;
  }
  const note = reason.value.trim();
  if (action.code === "cancel" && !note) {
    actionError.value = "请填写撤销原因。";
    return;
  }
  const started = generation;
  const actor = auth.user;
  busy.value = true;
  actionError.value = "";
  try {
    if (action.code === "submit") await submitChange(action.id, action.version);
    else await cancelChange(action.id, action.version, note);
    if (actor !== auth.user) return;
    if (started === generation) {
      dismiss();
      outcome.value = action.code === "submit" ? "申请已提交。" : "申请已撤销。";
    }
    await Promise.all([
      cache.invalidateQueries({ queryKey: ["asset"] }),
      cache.invalidateQueries({ queryKey: ["lifecycle", "todos"] }),
      cache.invalidateQueries({ queryKey: ["approval", "todo"] }),
      cache.invalidateQueries({ queryKey: ["notify", "messages"] }),
    ]);
  } catch (error) {
    if (started !== generation) return;
    dismiss();
    reloadRequired.value = true;
    // hardcode-ok: 05 第 6 节规定 HTTP 409 为乐观锁冲突的协议状态码，不是业务阈值。
    actionError.value = error instanceof ApiError && error.status === 409
      ? "单据已被他人修改，请刷新申请后核对。" : errorMessage(error);
  } finally {
    if (started === generation) busy.value = false;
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
      <AssetBack kind="change" />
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
      <el-button
        v-if="reloadRequired"
        @click="reload"
      >
        刷新申请
      </el-button>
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
          <div>
            <dt>拟变更使用状态</dt><dd>{{ describeCode(useStates, record.statusAfter) }}</dd>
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
        <form
          v-if="choice"
          class="confirm-form"
          @submit.prevent="apply"
        >
          <strong>确认{{ choice.code === 'submit' ? '提交' : '撤销' }}申请 {{ record.docNo }}？</strong>
          <label v-if="choice.code === 'cancel'">
            <span>撤销原因 <span
              class="tool-error"
              aria-hidden="true"
            >*</span></span>
            <textarea
              v-model="reason"
              rows="3"
              required
              :disabled="busy"
              aria-label="撤销原因"
            />
            <small>{{ reason.length }} 字</small>
          </label>
          <div class="tool-toolbar">
            <button
              type="submit"
              :class="{ danger: choice.code === 'cancel' }"
              :disabled="busy"
            >
              {{ busy ? '正在办理…' : choice.code === 'submit' ? '确认提交' : '确认撤销' }}
            </button>
            <button
              type="button"
              :disabled="busy"
              @click="dismiss(); actionError = ''"
            >
              返回核对
            </button>
          </div>
        </form>
        <div
          v-else-if="offered('submit') || offered('cancel')"
          class="tool-toolbar"
        >
          <button
            v-if="offered('submit')"
            type="button"
            class="primary"
            data-action="submit"
            :disabled="busy"
            @click="confirmAction('submit')"
          >
            提交
          </button>
          <button
            v-if="offered('cancel')"
            type="button"
            class="danger"
            data-action="cancel"
            :disabled="busy"
            @click="confirmAction('cancel')"
          >
            撤销
          </button>
        </div>
        <p
          v-else
          class="page-note"
        >
          当前没有可用的提交或撤销操作。
        </p>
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
.confirm-form, label { display: grid; gap: 10px; }
textarea { width: min(100%, 600px); resize: vertical; border: 1px solid var(--c-line-strong); background: var(--c-surface); padding: 8px; }
button { background: transparent; border: 1px solid var(--c-line-strong); border-radius: 3px; color: var(--c-text); padding: 7px 14px; cursor: pointer; }
.primary, button[type=submit] { background: var(--c-ink); border-color: var(--c-ink); color: #fff; }
button.danger { color: var(--c-alarm); border-color: var(--c-alarm); background: transparent; }
button:disabled { cursor: wait; opacity: .7; }
</style>
