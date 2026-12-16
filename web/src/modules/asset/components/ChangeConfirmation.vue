<script setup lang="ts">
import { computed, ref } from "vue";
import type { components } from "@/api/generated/schema";
import { actionLabels, type ChangeAction } from "../presentation";

const props = defineProps<{
  action: ChangeAction;
  record: components["schemas"]["EquipmentChangeRef"];
  busy: boolean;
  fields: Record<string, string[]>;
}>();
const emit = defineEmits<{ apply: [reason: string, executedAt: string]; dismiss: [] }>();
const time = ref("");
const reason = ref("");
const reasonLabel = computed(() => props.action === "execute" ? "执行原因" : "撤销原因");
const missingTime = ref(false);
const missingReason = ref(false);

function confirm(): void {
  if (props.busy) return;
  // 与 05 §7 和 formatDateTime 一致，以输入框明确标注的北京时间提交，不取浏览器所在时区。
  const actual = time.value.replace(/\.000$/, "");
  // hardcode-ok: datetime-local 在整分钟时省略秒，YYYY-MM-DDTHH:mm 为 16 个字符。
  const instant = actual ? actual + (actual.length === 16 ? ":00" : "") + "+08:00" : "";
  missingTime.value = props.action === "execute" && !Number.isFinite(Date.parse(instant));
  missingReason.value = props.action !== "submit" && !reason.value.trim();
  if (missingTime.value || missingReason.value) return;
  emit("apply", reason.value.trim(), instant);
}
</script>

<template>
  <form
    class="confirm-form"
    @submit.prevent="confirm"
  >
    <strong>{{ action === 'execute' ? '确认执行报废' : '确认' + actionLabels[action] + '申请' }} {{ record.docNo }}？</strong>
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
      <small>不得早于本次申请提交或当前安装开始时间，也不得晚于服务器当前时间。</small>
      <span
        v-if="missingTime || fields.executedAt"
        role="alert"
        class="tool-error"
      >{{ missingTime ? '请选择实际执行时间。' : fields.executedAt?.join('；') }}</span>
    </label>
    <label v-if="action !== 'submit'">
      <span>{{ reasonLabel }} <span
        class="tool-error"
        aria-hidden="true"
      >*</span></span>
      <textarea
        v-model="reason"
        rows="3"
        required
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
        {{ busy ? '正在办理…' : '确认' + actionLabels[action] }}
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
