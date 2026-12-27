<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from "vue";
import { useRoute } from "vue-router";
import {
  recordRunEvent, voidRunEvent, type RunEvent, type RunEventCreate, type RunEventPage, type RunEventVoid,
} from "@/api/asset-run-events";
import { ApiError, errorMessage, httpStatus } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";
import { hasAvailableAction } from "@/utils/actions";
import { formatDateTime } from "@/utils/date-time";
import { assetUuid } from "../history-display";
import { plantTime } from "../run-event-time";

type Draft =
  | { kind: "record"; version: number; type: RunEventCreate["eventType"]; confirmation?: RunEventCreate }
  | { kind: "void"; row: RunEvent };
type Operation =
  | { kind: "record"; key: string; body: RunEventCreate }
  | { kind: "void"; key: string; id: string; body: RunEventVoid };

const props = defineProps<{ equipmentId: string; view: RunEventPage | undefined; allowed: boolean }>();
const emit = defineEmits<{ refresh: [] }>();
const auth = useAuthStore();
const route = useRoute();
const draft = shallowRef<Draft>();
const retryable = shallowRef<Operation>();
const active = shallowRef<AbortController>();
const note = ref("");
const occurredAt = ref("");
const inferredStopAt = ref("");
const notice = ref("");
const attention = ref(false);
// hardcode-ok: 生成契约中的备注及作废原因长度，两者均为 200。
const textLimit = 200;
const confirming = computed(() => draft.value?.kind === "record" ? draft.value.confirmation : undefined);
const pending = computed(() => !!active.value);
const blocked = computed(() => pending.value || Boolean(retryable.value));
const mayWrite = computed(() => props.allowed && !!props.view && !!assetUuid(auth.user?.id)
  && auth.can("asset:run-event:record") && props.view.equipment.id === props.equipmentId);
const hasWriteAction = computed(() => mayWrite.value && Boolean(
  props.view?.runtime.availableActions.some(({ code }) => code === "start" || code === "stop")
  || props.view?.items.some((row) => hasAvailableAction(row.availableActions, "void")),
));

function recordOffered(type: RunEventCreate["eventType"], version: number) {
  return mayWrite.value && props.view?.runtime.equipmentVersion === version
    && hasAvailableAction(props.view.runtime.availableActions, type === "START" ? "start" : "stop");
}

function voidOffered(row: RunEvent) {
  return mayWrite.value && !!assetUuid(row.id) && row.equipmentId === props.equipmentId
    && props.view?.runtime.equipmentVersion === row.equipmentVersion
    && props.view.items.some((current) => current.id === row.id && current.version === row.version
      && hasAvailableAction(current.availableActions, "void"));
}

const offered = computed(() => {
  const form = draft.value;
  if (form?.kind === "record") return recordOffered(form.type, form.version);
  return form?.kind === "void" && voidOffered(form.row);
});
const valid = computed(() => {
  if (draft.value?.kind === "void") return !!note.value.trim() && note.value.trim().length <= textLimit;
  if (note.value.trim().length > textLimit || (occurredAt.value && !plantTime(occurredAt.value))) return false;
  return !confirming.value || Boolean(plantTime(occurredAt.value) && plantTime(inferredStopAt.value));
});

function closeDraft() {
  draft.value = undefined;
  note.value = "";
  occurredAt.value = "";
  inferredStopAt.value = "";
}

function reset() {
  active.value?.abort();
  active.value = undefined;
  retryable.value = undefined;
  notice.value = "";
  closeDraft();
}
watch([() => auth.user, () => route.fullPath, () => props.equipmentId, () => props.allowed], reset,
  { deep: true, flush: "sync" });
onBeforeUnmount(reset);

function openRecord(type: RunEventCreate["eventType"]) {
  const version = props.view?.runtime.equipmentVersion;
  if (blocked.value || version == null || !recordOffered(type, version)) return;
  closeDraft();
  notice.value = "";
  draft.value = { kind: "record", type, version };
}

function openVoid(row: RunEvent) {
  if (blocked.value || !voidOffered(row)) return;
  closeDraft();
  notice.value = "";
  draft.value = { kind: "void", row };
}

function submit() {
  const form = draft.value;
  if (!form || blocked.value || !offered.value || !valid.value) return;
  if (typeof crypto.randomUUID !== "function") {
    notice.value = "当前浏览器连接无法生成登记凭据，请使用系统的安全入口。";
    attention.value = true;
    closeDraft();
    return;
  }
  const key = crypto.randomUUID();
  if (form.kind === "void") {
    const { id, equipmentId, equipmentVersion, version } = form.row;
    void send({ kind: "void", key, id, body: { equipmentId, equipmentVersion, version, reason: note.value.trim() } });
    return;
  }
  const body: RunEventCreate = {
    equipmentId: props.equipmentId, version: form.version, eventType: form.type,
    occurredAt: plantTime(occurredAt.value), remark: note.value.trim() || undefined,
  };
  if (form.confirmation) {
    body.confirmed = true;
    body.inferredStopAt = plantTime(inferredStopAt.value);
  }
  void send({ kind: "record", key, body });
}

function matches(operation: Operation, result: RunEvent) {
  if (result.equipmentId !== operation.body.equipmentId || !assetUuid(result.id)) return false;
  if (operation.kind === "void") return result.id === operation.id && result.voided
    && result.version > operation.body.version && result.equipmentVersion > operation.body.equipmentVersion
    && result.voidReason === operation.body.reason;
  return result.eventType === operation.body.eventType && result.source === "MANUAL"
    && result.equipmentVersion > operation.body.version && Number.isFinite(Date.parse(result.occurredAt))
    && (result.remark ?? "") === (operation.body.remark ?? "")
    && (!operation.body.occurredAt || Date.parse(result.occurredAt) === Date.parse(operation.body.occurredAt));
}

function retry() {
  if (retryable.value && hasWriteAction.value && !pending.value) void send(retryable.value);
}

async function send(operation: Operation) {
  const controller = new AbortController();
  const replay = retryable.value === operation;
  active.value = controller;
  notice.value = "";
  try {
    const result = await (operation.kind === "record"
      ? recordRunEvent(operation.body, operation.key, controller.signal)
      : voidRunEvent(operation.id, operation.body, operation.key, controller.signal));
    if (active.value !== controller) return;
    if (!matches(operation, result)) throw new Error("写入回执与本次操作不一致");
    closeDraft();
    retryable.value = undefined;
    attention.value = false;
    notice.value = operation.kind === "record"
      ? "服务器已确认登记，请核对最新统计和启停原件。"
      : "服务器已确认作废，请核对作废原件与重算后的统计。";
  } catch (error) {
    if (active.value !== controller) return;
    attention.value = true;
    closeDraft();
    if (error instanceof ApiError && error.status === httpStatus.conflict
      && error.problem?.code === "ASSET-033" && operation.kind === "record"
      && operation.body.eventType === "START" && operation.body.confirmed !== true) {
      retryable.value = undefined;
      draft.value = { kind: "record", type: "START", version: operation.body.version, confirmation: operation.body };
      occurredAt.value = operation.body.occurredAt?.slice(0, 19) ?? "";
      note.value = operation.body.remark ?? "";
    } else if (error instanceof ApiError && [400, 401, 403, 404, 409, 422].includes(error.status) && !replay) {
      retryable.value = undefined;
      notice.value = errorMessage(error) + " 请核对最新统计和启停原件。";
    } else {
      retryable.value = operation;
      notice.value = "未能核实操作结果。请核对最新启停原件，或原样重试本次请求。";
    }
  } finally {
    if (active.value === controller) {
      active.value = undefined;
      emit("refresh");
    }
  }
}

function finishReview() {
  if (!props.view || pending.value) return;
  retryable.value = undefined;
  notice.value = "";
}

defineExpose({ openRecord, openVoid, blocked });
</script>

<template>
  <p
    v-if="notice"
    :role="attention ? 'alert' : 'status'"
  >
    {{ notice }}
  </p>
  <div
    v-if="retryable"
    class="tool-toolbar"
  >
    <el-button
      :loading="pending"
      :disabled="pending || !hasWriteAction"
      @click="retry"
    >
      原样重试
    </el-button>
    <el-button
      :disabled="pending || !view"
      @click="finishReview"
    >
      已核对原件，结束本次处理
    </el-button>
  </div>
  <el-dialog
    :model-value="Boolean(draft)"
    :title="draft?.kind === 'void' ? '确认作废启停记录' : confirming ? '确认推断上次停止' : '登记' + (draft?.type === 'START' ? '启动' : '停止')"
    width="min(480px, 94vw)"
    :show-close="!pending"
    :close-on-press-escape="!pending"
    :close-on-click-modal="false"
    @update:model-value="!$event && !pending && closeDraft()"
  >
    <form
      v-if="draft"
      class="run-event-form"
      @submit.prevent="submit"
    >
      <p
        v-if="!offered"
        role="status"
      >
        操作依据正在更新或已变化。若操作仍不可用，请关闭后重新核对。
      </p>
      <template v-if="draft.kind === 'record'">
        <p v-if="confirming">
          服务器发现上次启动尚未停止。请核对原件，填写两次启动之间的停止时刻。确认后，服务端会保留一条标记为推断的停止记录。
        </p>
        <label>
          发生时刻
          <input
            v-model="occurredAt"
            type="datetime-local"
            step="1"
            :required="Boolean(confirming)"
            :disabled="pending || Boolean(confirming?.occurredAt)"
          >
          <small>北京时间（UTC+08:00）{{ confirming ? '' : '，留空按服务器接收时刻登记' }}</small>
        </label>
        <label v-if="confirming">
          补记停止时刻
          <input
            v-model="inferredStopAt"
            type="datetime-local"
            step="1"
            required
            :disabled="pending"
          >
        </label>
        <label>
          备注
          <el-input
            v-model="note"
            type="textarea"
            :maxlength="textLimit"
            show-word-limit
            :disabled="pending || Boolean(confirming)"
          />
        </label>
      </template>
      <template v-else>
        <p>
          {{ draft.row.eventType === 'START' ? '启动' : '停止' }} · {{ formatDateTime(draft.row.occurredAt) }}。
          作废后保留这条原件和原因，由服务器重算运行小时。
        </p>
        <label>
          作废原因
          <el-input
            v-model="note"
            type="textarea"
            aria-label="作废原因"
            :maxlength="textLimit"
            show-word-limit
            :disabled="pending"
          />
        </label>
      </template>
      <div class="tool-toolbar">
        <el-button
          :disabled="pending"
          @click="closeDraft"
        >
          取消
        </el-button>
        <el-button
          native-type="submit"
          :type="draft.kind === 'void' ? 'danger' : 'primary'"
          :loading="pending"
          :disabled="pending || !offered || !valid"
        >
          {{ draft.kind === 'void' ? '确认作废' : confirming ? '确认补记并登记' : '提交登记' }}
        </el-button>
      </div>
    </form>
  </el-dialog>
</template>

<style scoped>
.run-event-form, label { display: grid; gap: 8px; }
.run-event-form .tool-toolbar { justify-content: flex-end; margin-top: 12px; }
input { padding: 6px 8px; border: 1px solid var(--c-line-strong); background: var(--c-surface); color: var(--c-text); }
small { color: var(--c-text-2); }
</style>
