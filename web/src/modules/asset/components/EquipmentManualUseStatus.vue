<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import type { components } from "@/api/generated/schema";
import { readAssessmentArchive, setEquipmentUseStatus, type AssessmentResult } from "@/api/equipment-technical-assessment";
import { ApiError, httpStatus } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";
import { hasAvailableAction } from "@/utils/actions";
import { assetUuid } from "../history-display";
import { techStates, useStates } from "../presentation";

const props = defineProps<{ equipment: components["schemas"]["EquipmentArchiveRef"]; historical: boolean }>();
const emit = defineEmits<{ settled: [result: AssessmentResult] }>();
const auth = useAuthStore();
// B01 §3.2 / Q-511：保留审批状态不出现在选择项，服务端仍是最终授权和状态校验。
const manualStates = ["RUNNING", "STANDBY", "UNDER_REPAIR", "OUTSOURCED", "IDLE"] as const;
type ManualState = (typeof manualStates)[number];
const isManual = (value?: string): value is ManualState => manualStates.some((state) => state === value);
// hardcode-ok: 乐观版本和原因长度来自已发布请求契约。
const versionMax = 2_147_483_647, reasonLimit = 300;
const eligible = computed(() => {
  const value = props.equipment;
  return Boolean(!props.historical && assetUuid(value.id) && assetUuid(auth.user?.id)
    && auth.can("asset:equipment:view") && auth.can("asset:equipment:status")
    && isManual(value.useStatus) && techStates.has(value.techStatus ?? "") && value.version != null
    && Number.isInteger(value.version) && value.version >= 0 && value.version < versionMax
    && hasAvailableAction(value.availableActions, "set-use-status"));
});
const opened = ref(false);
const saving = ref(false);
const status = ref<ManualState | "">("");
const reason = ref("");
let action: AbortController | undefined;
function clear() {
  action?.abort();
  action = undefined;
  opened.value = false;
  saving.value = false;
  status.value = "";
  reason.value = "";
}
watch([() => auth.user, () => props.equipment, () => props.historical], clear, { deep: true, flush: "sync" });
onBeforeUnmount(clear);
const ready = computed(() => eligible.value && !saving.value && isManual(status.value)
  && status.value !== props.equipment.useStatus && !!reason.value.trim() && reason.value.trim().length <= reasonLimit);

async function confirm(): Promise<void> {
  const { id, version, techStatus } = props.equipment;
  const next = status.value;
  if (!ready.value || !opened.value || !assetUuid(id) || !id || version == null || !techStatus || !isManual(next)) return;
  const controller = new AbortController();
  action = controller;
  saving.value = true;
  let answer: AssessmentResult = { state: "unverified", message: "未能确认本次使用状态调整。请核对档案和履历，不会自动重复提交。" };
  try {
    const result = await setEquipmentUseStatus(id, { version, status: next, reason: reason.value.trim() }, controller.signal);
    if (action !== controller) return;
    if (result.id === id && result.version === version + 1 && result.useStatus === next && result.techStatus === techStatus) {
      const current = await readAssessmentArchive(id, controller.signal);
      if (current.id === id && current.version === result.version && current.useStatus === next && current.techStatus === techStatus) {
        answer = { state: "verified", archive: current };
      }
    }
  } catch (failure) {
    if (failure instanceof ApiError && failure.status === httpStatus.conflict) {
      answer = { state: "unverified", message: "版本或使用状态已变化。请核对最新档案并重新确认，不会自动重复提交。" };
    } else if (failure instanceof ApiError && [401, 403, 404].includes(failure.status)) {
      answer = { state: "unverified", message: "当前不能调整这台设备。请重新核对可见档案，不会重复提交。" };
    }
  }
  if (action !== controller || !eligible.value) return;
  clear();
  emit("settled", answer);
}
</script>

<template>
  <template v-if="eligible">
    <el-button
      link
      data-manual-use-status
      @click="opened = true"
    >
      调整使用状态
    </el-button>
    <el-dialog
      :model-value="opened"
      title="调整设备使用状态"
      width="min(450px, 94vw)"
      :show-close="!saving"
      :close-on-press-escape="!saving"
      :close-on-click-modal="!saving"
      @update:model-value="(value: boolean) => !value && !saving && clear()"
    >
      <p><strong>{{ equipment.equipCode }} · {{ equipment.name }}</strong></p>
      <p>当前：{{ useStates.get(equipment.useStatus ?? "") }}。本操作不改变技术状况；封存、启封和报废仍走设备变动申请。</p>
      <label class="manual-field">
        新的使用状态
        <select
          v-model="status"
          aria-label="新的使用状态"
          :disabled="saving"
        >
          <option value="">请选择</option>
          <option
            v-for="value in manualStates"
            :key="value"
            :value="value"
            :disabled="value === equipment.useStatus"
          >
            {{ useStates.get(value) }}
          </option>
        </select>
      </label>
      <label class="manual-field">
        调整原因（必填）
        <textarea
          v-model="reason"
          aria-label="调整原因"
          :maxlength="reasonLimit"
          :disabled="saving"
          rows="3"
        />
      </label>
      <template #footer>
        <el-button
          :disabled="saving"
          @click="clear"
        >
          取消
        </el-button>
        <el-button
          type="primary"
          :disabled="!ready"
          :loading="saving"
          @click="confirm"
        >
          确认调整使用状态
        </el-button>
      </template>
    </el-dialog>
  </template>
</template>

<style scoped>
.manual-field { display: grid; gap: 5px; margin-block: 10px; }
.manual-field select, .manual-field textarea { padding: 7px; color: var(--c-text); background: var(--c-surface); border: 1px solid var(--c-line-strong); }
</style>
