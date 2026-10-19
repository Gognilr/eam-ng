<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from "vue";
import { currentMaintenanceNotice } from "@/api/ops";
import { useAuthStore } from "@/app/stores/auth";
import { formatDateTime } from "@/utils/date-time";

type Notice = NonNullable<Awaited<ReturnType<typeof currentMaintenanceNotice>>["current"]>;
const notice = ref<Notice | null>(null);
const uncertain = ref(false);
const auth = useAuthStore();
let timer: ReturnType<typeof setInterval> | undefined;
let loading = false;
let disposed = false;
let generation = 0;

watch(
  () => auth.user,
  () => {
    generation += 1;
    notice.value = null;
    uncertain.value = !navigator.onLine;
    loading = false;
    if (auth.isAuthenticated) void refresh();
  },
  { deep: true, flush: "sync" },
);

async function refresh(): Promise<void> {
  if (
    disposed ||
    loading ||
    !auth.isAuthenticated ||
    document.visibilityState !== "visible" ||
    !navigator.onLine
  )
    return;
  const requestGeneration = generation;
  loading = true;
  try {
    const result = await currentMaintenanceNotice();
    if (!disposed && requestGeneration === generation) {
      notice.value = result.current ?? null;
      uncertain.value = !navigator.onLine;
    }
  } catch {
    // 规格：P4 7.2 / Q-261；保留最后可信公告，失败不能表现为维护已结束。
    if (!disposed && requestGeneration === generation) uncertain.value = true;
  } finally {
    if (requestGeneration === generation) loading = false;
  }
}

function offline(): void {
  uncertain.value = true;
}

onMounted(() => {
  if (!navigator.onLine) uncertain.value = true;
  void refresh();
  timer = setInterval(() => void refresh(), 30_000);
  document.addEventListener("visibilitychange", refresh);
  window.addEventListener("pageshow", refresh);
  window.addEventListener("online", refresh);
  window.addEventListener("offline", offline);
});

onBeforeUnmount(() => {
  disposed = true;
  clearInterval(timer);
  document.removeEventListener("visibilitychange", refresh);
  window.removeEventListener("pageshow", refresh);
  window.removeEventListener("online", refresh);
  window.removeEventListener("offline", offline);
});
</script>

<template>
  <section
    v-if="notice || uncertain"
    class="maintenance-notice"
    role="status"
    aria-live="polite"
  >
    <template v-if="notice">
      <strong>{{ notice.title }}</strong>
      <p>
        计划开始：{{ formatDateTime(notice.plannedStartAt) }}；预计结束：{{
          formatDateTime(notice.expectedEndAt)
        }}
      </p>
      <p>{{ notice.expectedImpact }}</p>
      <p>{{ notice.securityNote }}</p>
    </template>
    <p
      v-if="uncertain"
      class="uncertain"
    >
      状态暂不可确认，请在恢复连接后核对维护公告。
    </p>
  </section>
</template>

<style scoped>
.maintenance-notice {
  padding: 12px 24px;
  border-bottom: 1px solid var(--c-line);
  background: var(--c-surface);
  color: var(--c-text);
}

.maintenance-notice p {
  margin: 4px 0 0;
}

.uncertain {
  color: var(--c-text-2);
}

@media (max-width: 760px) {
  .maintenance-notice {
    padding: 12px 14px;
  }
}
</style>
