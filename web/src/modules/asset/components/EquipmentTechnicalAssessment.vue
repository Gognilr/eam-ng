<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import type { components } from "@/api/generated/schema";
import { assessTechnicalCondition, readAssessmentArchive, type AssessmentResult } from "@/api/equipment-technical-assessment";
import { ApiError, httpStatus } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";
import { hasAvailableAction } from "@/utils/actions";
import { assetUuid } from "../history-display";
import { techStates } from "../presentation";

const props = defineProps<{ equipment: components["schemas"]["EquipmentArchiveRef"]; historical: boolean }>();
const emit = defineEmits<{ settled: [result: AssessmentResult] }>();
const auth = useAuthStore();
const id = computed(() => assetUuid(props.equipment.id));
const actor = computed(() => assetUuid(auth.user?.id));
// hardcode-ok: B01 Q-512 与 EquipmentStatusChangeRequest 的版本/原因约束，不是配置策略。
const reasonLimit = 300, maxVersion = 2_147_483_647;
const allowed = computed(() => Boolean(id.value && actor.value && !props.historical
  && auth.can("asset:equipment:view") && auth.can("asset:equipment:status")
  && props.equipment.useStatus && props.equipment.useStatus !== "SCRAPPED"
  && techStates.has(props.equipment.techStatus ?? "")
  && Number.isInteger(props.equipment.version) && props.equipment.version! >= 0 && props.equipment.version! < maxVersion
  && hasAvailableAction(props.equipment.availableActions, "set-tech-status")));
const open = ref(false);
const pending = ref(false);
type TechnicalStatus = Extract<components["schemas"]["EquipmentStatusChangeRequest"]["status"], "GOOD" | "DEFECTIVE" | "BAD">;
const status = ref<TechnicalStatus | "">("");
const reason = ref("");
let active: AbortController | undefined;
function reset(): void {
  active?.abort();
  active = undefined;
  open.value = false;
  pending.value = false;
  status.value = "";
  reason.value = "";
}
watch([() => auth.user, () => props.equipment, () => props.historical], reset, { deep: true, flush: "sync" });
onBeforeUnmount(reset);
const ready = computed(() => allowed.value && !pending.value && techStates.has(status.value)
  && status.value !== props.equipment.techStatus && !!reason.value.trim() && reason.value.trim().length <= reasonLimit);

async function confirm(): Promise<void> {
  const key = id.value;
  const version = props.equipment.version;
  const originalUse = props.equipment.useStatus;
  const requested = status.value;
  if (!open.value || !ready.value || !key || version == null || !originalUse || !requested) return;
  const controller = new AbortController();
  active = controller;
  pending.value = true;
  let answer: AssessmentResult = { state: "unverified", message: "未能确认本次评定结果。请核对最新档案与履历，不会自动重复提交。" };
  try {
    const result = await assessTechnicalCondition(key, { version, status: requested, reason: reason.value.trim() }, controller.signal);
    if (active !== controller) return;
    if (result.id === key && result.version === version + 1 && result.techStatus === requested && result.useStatus === originalUse) {
      const archive = await readAssessmentArchive(key, controller.signal);
      if (archive.id === key && archive.version === result.version && archive.techStatus === requested && archive.useStatus === originalUse) {
        answer = { state: "verified", archive };
      }
    }
  } catch (failure) {
    if (failure instanceof ApiError && failure.status === httpStatus.conflict) {
      answer = { state: "unverified", message: "档案版本或状态已变化。请核对最新档案后再决定是否评定，不会自动重复提交。" };
    } else if (failure instanceof ApiError && [401, 403, 404].includes(failure.status)) {
      answer = { state: "unverified", message: "当前不能评定这台设备。请重新核对可见档案，不会重复提交。" };
    }
  }
  if (active !== controller || !allowed.value) return;
  reset();
  emit("settled", answer);
}
</script>

<template>
  <template v-if="allowed">
    <el-button
      link
      data-technical-assessment
      @click="open = true"
    >
      评定技术状况
    </el-button>
    <el-dialog
      :model-value="open"
      title="评定设备技术状况"
      width="min(450px, 94vw)"
      :show-close="!pending"
      :close-on-press-escape="!pending"
      :close-on-click-modal="!pending"
      @update:model-value="(value: boolean) => !value && !pending && reset()"
    >
      <p><strong>{{ equipment.equipCode }} · {{ equipment.name }}</strong></p>
      <p>当前技术状况：{{ techStates.get(equipment.techStatus ?? "") }}。本操作只评定技术状况，不改变使用状态。</p>
      <label class="assessment-field">
        新的技术状况
        <select
          v-model="status"
          aria-label="新的技术状况"
          :disabled="pending"
        >
          <option value="">请选择</option>
          <option
            v-for="[value, label] in techStates"
            :key="value"
            :value="value"
            :disabled="value === equipment.techStatus"
          >
            {{ label }}
          </option>
        </select>
      </label>
      <label class="assessment-field">
        评定依据（必填）
        <textarea
          v-model="reason"
          aria-label="评定依据"
          :maxlength="reasonLimit"
          :disabled="pending"
          rows="3"
        />
      </label>
      <template #footer>
        <el-button
          :disabled="pending"
          @click="reset"
        >
          取消
        </el-button>
        <el-button
          type="primary"
          :disabled="!ready"
          :loading="pending"
          @click="confirm"
        >
          确认提交评定
        </el-button>
      </template>
    </el-dialog>
  </template>
</template>

<style scoped>
.assessment-field { display: grid; gap: 5px; margin-block: 10px; }
.assessment-field select, .assessment-field textarea { padding: 7px; color: var(--c-text); background: var(--c-surface); border: 1px solid var(--c-line-strong); }
</style>
