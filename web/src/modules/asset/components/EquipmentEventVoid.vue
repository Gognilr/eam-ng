<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import type { components } from "@/api/generated/schema";
import { voidEquipmentEvent } from "@/api/equipment-history";
import { ApiError, httpStatus } from "@/api/problem";
import { hasAvailableAction } from "@/utils/actions";
import { formatDateTime } from "@/utils/date-time";
import { useAuthStore } from "@/app/stores/auth";
import { assetUuid } from "../history-display";

type Event = components["schemas"]["EquipmentEventRef"];
const props = defineProps<{ equipmentId: string; event: Event }>();
const emit = defineEmits<{ readback: [message: string] }>();
const auth = useAuthStore();
// hardcode-ok: 作废原因数据库容量及已发布请求契约上限，不是业务配置。
const reasonLimit = 300;
const offered = computed(() => auth.can("asset:equipment:record")
  && props.event.equipmentId === props.equipmentId && !!assetUuid(props.event.id)
  && Number.isSafeInteger(props.event.version) && (props.event.version ?? -1) >= 0
  && hasAvailableAction(props.event.availableActions, "void"));
const opened = ref(false);
const pending = ref(false);
const reason = ref("");
const locked = ref(false);
let generation = 0;

function reset(): void {
  generation++;
  opened.value = false;
  pending.value = false;
  reason.value = "";
  locked.value = false;
}
watch([() => auth.user, () => props.event.id, () => props.event.version, () => props.equipmentId, offered], reset,
  { deep: true, flush: "sync" });
onBeforeUnmount(reset);

async function submit(): Promise<void> {
  const id = props.event.id;
  const version = props.event.version;
  const equipmentId = props.equipmentId;
  const note = reason.value.trim();
  if (!offered.value || !opened.value || pending.value || locked.value || !id || version === undefined
    || !note || note.length > reasonLimit) return;
  const current = generation;
  pending.value = true;
  locked.value = true;
  let message = "未能核实作废结果，已重新读取设备履历，请先核对原记录。";
  try {
    const result = await voidEquipmentEvent(equipmentId, id, { version, reason: note });
    if (result.equipmentId === equipmentId && result.id === id && result.version === version + 1
      && result.voided === true && result.voidReason === note) {
      message = "服务器已确认作废，原记录保留；请核对下方履历。";
    }
  } catch (error) {
    if (error instanceof ApiError && error.status === httpStatus.conflict) {
      message = "履历版本或可用操作已变化，请核对最新记录。";
    } else if (error instanceof ApiError && [401, 403, 404].includes(error.status)) {
      message = "当前不能作废该履历，请核对最新记录。";
    }
  } finally {
    if (current !== generation) return;
    pending.value = false;
    opened.value = false;
    reason.value = "";
    emit("readback", message);
  }
}
</script>

<template>
  <template v-if="offered">
    <el-button
      link
      :disabled="locked"
      @click="opened = true"
    >
      作废履历
    </el-button>
    <el-dialog
      v-model="opened"
      title="确认作废履历"
      width="min(430px, 94vw)"
      :show-close="!pending"
      :close-on-press-escape="!pending"
      :close-on-click-modal="!pending"
      @closed="reason = ''"
    >
      <p><strong>{{ event.title || "本条设备履历" }}</strong></p>
      <p>{{ formatDateTime(event.occurredAt, "时间未提供") }} · 作废后保留原记录与原因，不删除历史。</p>
      <el-input
        v-model="reason"
        aria-label="作废原因"
        placeholder="填写必填的作废原因"
        type="textarea"
        :maxlength="reasonLimit"
        :disabled="pending"
      />
      <template #footer>
        <el-button
          :disabled="pending"
          @click="opened = false"
        >
          取消
        </el-button>
        <el-button
          type="danger"
          :disabled="pending || !reason.trim()"
          :loading="pending"
          @click="submit"
        >
          确认作废
        </el-button>
      </template>
    </el-dialog>
  </template>
</template>
