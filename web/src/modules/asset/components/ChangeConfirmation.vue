<script setup lang="ts">
import { computed, ref } from "vue";
import type { components } from "@/api/generated/schema";
import { installationExecution } from "../installation-execution";
import { changeActionLabel, describeCode, sealTarget, useStates, type ChangeAction } from "../presentation";

const props = defineProps<{
  action: ChangeAction;
  record: components["schemas"]["EquipmentChangeRef"];
  busy: boolean;
  fields: Record<string, string[]>;
}>();
const emit = defineEmits<{ apply: [reason: string, executedAt: string]; dismiss: [] }>();
const time = ref("");
const reason = ref("");
const installation = computed(() => props.action === "execute" ? installationExecution(props.record) : undefined);
const actionLabel = computed(() => installation.value?.label ?? changeActionLabel(props.action, props.record.changeType));
const target = computed(() => sealTarget(props.record.changeType, props.record.statusAfter));
const reasonRequired = computed(() => props.action === "cancel" || (props.action === "execute" && !installation.value));
const reasonLabel = computed(() => installation.value ? "执行备注（选填）"
  : props.action === "execute" ? "执行原因" : "撤销原因");
const missingTime = ref(false);
const missingReason = ref(false);

function confirm(): void {
  if (props.busy) return;
  // 与 05 §7 和 formatDateTime 一致，以输入框明确标注的北京时间提交，不取浏览器所在时区。
  const actual = time.value.replace(/\.000$/, "");
  // hardcode-ok: datetime-local 在整分钟时省略秒，YYYY-MM-DDTHH:mm 为 16 个字符。
  const instant = actual ? actual + (actual.length === 16 ? ":00" : "") + "+08:00" : "";
  missingTime.value = props.action === "execute" && !Number.isFinite(Date.parse(instant));
  missingReason.value = reasonRequired.value && !reason.value.trim();
  if (missingTime.value || missingReason.value) return;
  emit("apply", reason.value.trim(), instant);
}
</script>

<template>
  <form
    class="confirm-form"
    @submit.prevent="confirm"
  >
    <strong>{{ '确认' + actionLabel + (action === 'execute' ? '' : '申请') }} {{ record.docNo }}？</strong>
    <template v-if="record.changeType === 'SCRAP'">
      <p>
        报废设备：<span class="font-mono">{{ record.equipmentCode || record.equipmentId }}</span>
        {{ record.equipmentName }}
      </p>
      <p v-if="action === 'submit'">
        提交后设备转为待报废。审批通过后仍需执行，才会正式报废。
      </p>
      <p v-else-if="action === 'cancel'">
        撤销后该申请终止。如已占用待报废状态，将恢复申请前的使用状态。
      </p>
      <p
        v-else
        class="tool-error"
      >
        执行后设备将正式报废，不能再撤销此申请。如仍有安装记录，将结束本次安装并释放位号。
      </p>
    </template>
    <template v-if="action === 'execute' && target">
      <p>申请设备：<span class="font-mono">{{ record.equipmentCode }}</span> {{ record.equipmentName }}</p>
      <p>使用状态将设置为：{{ describeCode(useStates, target) }}。</p>
    </template>
    <template v-if="installation">
      <p>设备：<span class="font-mono">{{ record.equipmentCode }}</span> {{ record.equipmentName }}</p>
      <p v-if="installation.from">
        原位号标识：<span class="font-mono">{{ installation.from }}</span>
      </p>
      <p v-if="installation.to">
        目标位号标识：<span class="font-mono">{{ installation.to }}</span>；属地按目标位号确定。
      </p>
      <p v-else-if="installation.toOwner">
        目标保管单位标识：<span class="font-mono">{{ installation.toOwner }}</span>
      </p>
      <p v-if="record.changeType === 'REMOVE'">
        只登记拆下入库，不安装到其他位号。
      </p>
      <p>请确认该变动已经实际发生。此操作只登记记录，不控制现场设备。</p>
    </template>
    <label v-if="action === 'execute'">
      <span>实际执行时间（北京时间） <span
        class="tool-error"
        aria-hidden="true"
      >*</span></span>
      <input
        v-model="time"
        type="datetime-local"
        step="1"
        required
        aria-label="实际执行时间（北京时间）"
        :disabled="busy"
        @input="missingTime = false"
      >
      <small v-if="installation">不得晚于服务器当前时间；有原安装的，须核对实际拆下时间。</small>
      <small v-else-if="record.changeType === 'SCRAP'">不得早于本次申请提交或当前安装开始时间，也不得晚于服务器当前时间。</small>
      <small v-else>填写实际已发生的时间，以服务器校验为准。</small>
      <span
        v-if="missingTime || fields.executedAt"
        role="alert"
        class="tool-error"
      >{{ missingTime ? '请选择实际执行时间。' : fields.executedAt?.join('；') }}</span>
    </label>
    <label v-if="action !== 'submit'">
      <span>{{ reasonLabel }} <span
        v-if="reasonRequired"
        class="tool-error"
        aria-hidden="true"
      >*</span></span>
      <textarea
        v-model="reason"
        rows="3"
        :required="reasonRequired"
        :disabled="busy"
        :aria-label="reasonLabel"
        @input="missingReason = false"
      />
      <small>{{ reason.length }} 字</small>
      <span
        v-if="missingReason || fields.reason"
        role="alert"
        class="tool-error"
      >{{ missingReason ? '请填写' + reasonLabel + '。' : fields.reason?.join('；') }}</span>
    </label>
    <div class="tool-toolbar">
      <button
        type="submit"
        :class="{ danger: action !== 'submit' }"
        :disabled="busy"
      >
        {{ busy ? '正在办理…' : '确认' + actionLabel }}
      </button>
      <button
        type="button"
        :disabled="busy"
        @click="emit('dismiss')"
      >
        返回核对
      </button>
    </div>
  </form>
</template>

<style scoped>
.confirm-form, label { display: grid; gap: 10px; }
p { margin: 0; overflow-wrap: anywhere; }
input, textarea { color: var(--c-text); border: 1px solid var(--c-line-strong); background: var(--c-surface); padding: 8px; }
input { justify-self: start; max-width: 100%; }
textarea { width: min(100%, 600px); resize: vertical; }
button { background: transparent; border: 1px solid var(--c-line-strong); border-radius: 3px; color: var(--c-text); padding: 7px 14px; cursor: pointer; }
button[type=submit] { background: var(--c-ink); border-color: var(--c-ink); color: #fff; }
button.danger { color: var(--c-alarm); border-color: var(--c-alarm); background: transparent; }
button:disabled { cursor: wait; opacity: .7; }
</style>
