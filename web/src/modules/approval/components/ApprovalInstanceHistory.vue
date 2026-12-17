<script setup lang="ts">
import { shallowRef, ref, watch } from "vue";
import { useAuthStore } from "@/app/stores/auth";
import { getInstance } from "@/api/approval";
import { ApiError, errorMessage } from "@/api/problem";
import { formatDateTime } from "@/utils/date-time";

type Instance = Awaited<ReturnType<typeof getInstance>>;
const props = defineProps<{ selection: { instanceId: string; docId: string; docType: string } }>();
const auth = useAuthStore();
const emit = defineEmits<{ close: [] }>();
const instance = shallowRef<Instance>();
const loading = ref(false);
const failure = ref("");
const revision = ref(0);
const actionLabels: Readonly<Record<string, string>> = {
  START: "发起审批", APPROVE: "通过", REJECT: "驳回", RETURN: "退回",
  TRANSFER: "转办", ADD_SIGN: "加签", WITHDRAW: "撤回", ADMIN_REASSIGN: "管理员改派", FALLBACK: "后备策略",
};

watch([() => props.selection, () => auth.user, revision], async ([selection, user], _, onCleanup) => {
  let current = true;
  onCleanup(() => { current = false; });
  instance.value = undefined;
  failure.value = "";
  loading.value = false;
  if (!user?.id) return;
  loading.value = true;
  try {
    const response = await getInstance(selection.instanceId);
    if (!current) return;
    // 只附属于该实例的履历，不从同一单据的其他轮次补充。
    if (response.id !== selection.instanceId || response.docId !== selection.docId || response.docType !== selection.docType
        || response.history?.some((event) => event.instanceId !== selection.instanceId)) {
      throw new Error("审批记录与本次选择不符。");
    }
    instance.value = response;
  } catch (error) {
    if (current) failure.value = error instanceof ApiError && [401, 403, 404].includes(error.status)
      ? "当前无法查看该审批记录。" : errorMessage(error);
  } finally {
    if (current) loading.value = false;
  }
}, { immediate: true, flush: "sync" });

function label(action?: string): string {
  return action ? (Object.hasOwn(actionLabels, action) ? actionLabels[action]! : action) : "未提供动作";
}
</script>

<template>
  <el-drawer
    :model-value="true"
    title="审批经过"
    size="min(620px, 100vw)"
    @update:model-value="(value: boolean) => !value && emit('close')"
  >
    <p
      v-if="loading"
      role="status"
    >
      正在读取所选审批记录…
    </p>
    <div
      v-if="failure"
      role="alert"
      class="tool-error"
    >
      {{ failure }}
      <el-button
        link
        @click="revision++"
      >
        重新读取
      </el-button>
    </div>
    <div
      v-if="instance"
      class="instance-summary"
    >
      <h3>{{ instance.docTitle || '当前审批记录' }}</h3>
      <p v-if="instance.docNo || instance.flowVersionNo != null">
        <span
          v-if="instance.docNo"
          class="font-mono"
        >{{ instance.docNo }}</span>
        <span v-if="instance.flowVersionNo != null"> · 流程版本 V{{ instance.flowVersionNo }}</span>
      </p>
      <ol
        v-if="instance.history?.length"
        class="event-list"
      >
        <li
          v-for="(event, index) in instance.history"
          :key="event.id ?? index"
        >
          <header>
            <strong>{{ label(event.action) }}</strong>
            <span v-if="event.operatorName">{{ event.operatorName }}</span>
            <span
              v-if="event.nodeCode"
              class="font-mono"
            >{{ event.nodeCode }}</span>
            <time :datetime="event.occurredAt">{{ formatDateTime(event.occurredAt, '时间未提供') }}</time>
          </header>
          <p v-if="event.opinion">
            {{ event.opinion }}
          </p>
        </li>
      </ol>
      <p
        v-else
        role="status"
      >
        本轮暂无办理记录。
      </p>
    </div>
    <template #footer>
      <el-button @click="emit('close')">
        关闭详情
      </el-button>
    </template>
  </el-drawer>
</template>

<style scoped>
.instance-summary { overflow-wrap: anywhere; }
h3 { margin-top: 0; }
.event-list { list-style: none; margin: 16px 0 0; padding: 0; }
.event-list li { border-top: 1px solid var(--c-line); padding: 12px 0; }
.event-list header { display: flex; flex-wrap: wrap; gap: 4px 12px; }
.event-list time, .event-list header span { color: var(--c-text-2); font-size: 13px; }
.event-list p { margin: 6px 0 0; white-space: pre-wrap; }
</style>
