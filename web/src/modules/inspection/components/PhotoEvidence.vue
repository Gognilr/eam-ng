<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { inspection } from "@/api/inspection";
import { useInspectionRead } from "../requests";

const props = defineProps<{ fileIds: string[] }>();
const selected = ref<string>();
const selection = computed(() =>
  selected.value && props.fileIds.includes(selected.value) ? selected.value : undefined,
);
const supportedTypes = new Set(["image/jpeg", "image/png", "image/webp"]);
const photo = useInspectionRead(
  () => selection.value,
  async (id, signal) => {
    const blob = await inspection.photo(id, signal);
    if (!supportedTypes.has(blob.type) || !blob.size) throw new Error("该文件无法作为照片预览。");
    return blob;
  },
  false,
);
const source = ref<string>();
watch(
  photo.data,
  (blob, _, onCleanup) => {
    source.value = undefined;
    if (!blob) return;
    const url = URL.createObjectURL(blob);
    source.value = url;
    onCleanup(() => URL.revokeObjectURL(url));
  },
  { flush: "sync" },
);
</script>

<template>
  <div
    v-if="fileIds.length"
    class="inspection-stack"
  >
    <div class="inspection-line">
      <button
        v-for="(id, index) in fileIds"
        :key="id"
        type="button"
        :aria-pressed="selection === id"
        @click="selected = id"
      >
        查看照片 {{ index + 1 }}
      </button>
      <button
        v-if="selection"
        type="button"
        @click="selected = undefined"
      >
        关闭照片
      </button>
    </div>
    <p
      v-if="photo.busy.value"
      role="status"
    >
      正在读取受控照片…
    </p>
    <p
      v-else-if="photo.failure.value"
      role="alert"
    >
      {{ photo.failure.value }}
      <button
        type="button"
        @click="photo.refresh"
      >
        重试照片
      </button>
    </p>
    <img
      v-else-if="source && selection"
      :key="source"
      :src="source"
      :alt="'现场照片 ' + (fileIds.indexOf(selection) + 1)"
      class="inspection-photo"
    />
  </div>
</template>
