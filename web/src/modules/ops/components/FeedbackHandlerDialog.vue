<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from "vue";
import { useQueryClient } from "@tanstack/vue-query";
import type { components } from "@/api/generated/schema";
import { feedbackDetail, handleFeedback } from "@/api/ops";
import { ApiError, errorMessage, httpStatus } from "@/api/problem";

type Feedback = components["schemas"]["FeedbackView"];
const props = defineProps<{ feedbackId: string }>();
const emit = defineEmits<{ close: []; download: [fileId: string] }>();
const cache = useQueryClient();
const current = ref<Feedback>();
const resolution = ref("");
const edited = ref(false);
const reading = ref(false);
const submitting = ref(false);
const failure = ref("");
const notice = ref("");
const actions = computed(() => current.value?.availableActions ?? []);
let readRequest: AbortController | undefined;
let active = true;

function checked(value: Feedback): Feedback {
  if (value.id !== props.feedbackId || typeof value.version !== "number" || !Number.isInteger(value.version) || value.version < 0) {
    throw new Error("未能核对反馈编号和版本，请重新读取。");
  }
  return value;
}
async function read(): Promise<void> {
  readRequest?.abort();
  const request = new AbortController();
  readRequest = request;
  current.value = undefined;
  reading.value = true;
  failure.value = "";
  try {
    const value = await feedbackDetail(props.feedbackId, request.signal);
    if (active && !request.signal.aborted) {
      current.value = checked(value);
      if (!edited.value) resolution.value = value.resolution ?? "";
    }
  } catch (error) {
    if (active && !request.signal.aborted) failure.value = errorMessage(error);
  } finally {
    if (readRequest === request) {
      readRequest = undefined;
      reading.value = false;
    }
  }
}
async function handle(action?: string): Promise<void> {
  const selected = current.value;
  if (reading.value || submitting.value || !selected || selected.version === undefined ||
    !action || !actions.value.some(({ code }) => code === action)) return;
  submitting.value = true;
  failure.value = "";
  notice.value = "";
  try {
    const value = await handleFeedback(props.feedbackId, action, selected.version, resolution.value);
    void cache.invalidateQueries({ queryKey: ["ops", "feedback"] });
    if (active) {
      current.value = checked(value);
      resolution.value = value.resolution ?? "";
      edited.value = false;
      notice.value = "已按本次回执更新。";
    }
  } catch (error) {
    if (!active) return;
    if (error instanceof ApiError && error.status === httpStatus.conflict) {
      notice.value = "反馈已被更新，请核对当前状态后再处理。没有自动重试，已保留你填写的结论。";
      void cache.invalidateQueries({ queryKey: ["ops", "feedback"] });
      await read();
    } else if (error instanceof ApiError && error.status === httpStatus.unprocessableContent) {
      failure.value = errorMessage(error);
    } else {
      // 不确定服务端是否已提交，不能继续用旧版本重试写入。
      current.value = undefined;
      failure.value = errorMessage(error);
      notice.value = "请重新读取反馈，核对本次结果后再处理。";
    }
  } finally {
    if (active) submitting.value = false;
  }
}

onMounted(read);
onBeforeUnmount(() => {
  active = false;
  readRequest?.abort();
});
</script>

<template>
  <el-dialog
    :model-value="true"
    title="处理反馈"
    width="min(680px, 94vw)"
    @close="emit('close')"
  >
    <p
      v-if="notice"
      role="status"
    >
      {{ notice }}
    </p>
    <p
      v-if="reading"
      role="status"
    >
      正在核对反馈…
    </p>
    <div
      v-else-if="failure"
      role="alert"
    >
      <p>{{ failure }}</p>
      <el-button
        v-if="!current"
        @click="read"
      >
        重新读取
      </el-button>
    </div>
    <template v-if="current">
      <p class="feedback-description">
        {{ current.description }}
      </p>
      <p class="font-mono">
        {{ current.channel }} · {{ current.route }} · {{ current.status }}
      </p>
      <el-button
        v-if="current.screenshotFileId"
        @click="emit('download', current.screenshotFileId)"
      >
        下载截图
      </el-button>
    </template>
    <el-input
      v-if="current || edited"
      v-model="resolution"
      type="textarea"
      :rows="4"
      :maxlength="3000"
      :readonly="!current || !actions.length || submitting"
      show-word-limit
      aria-label="处理结论"
      @input="edited = true"
    />
    <div
      v-if="current && actions.length"
      class="tool-toolbar"
    >
      <el-button
        v-for="action in actions"
        :key="action.code"
        :loading="submitting"
        @click="handle(action.code)"
      >
        {{ action.label }}
      </el-button>
    </div>
  </el-dialog>
</template>

<style scoped>
.feedback-description { white-space: pre-wrap; overflow-wrap: anywhere; }
.el-textarea { margin: 14px 0; }
</style>
