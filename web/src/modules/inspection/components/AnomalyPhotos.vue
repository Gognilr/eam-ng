<script setup lang="ts">
import { onScopeDispose, ref } from "vue";
import { uploadFile } from "@/api/client";
import { errorMessage } from "@/api/problem";
import type { InspectionSchema } from "@/api/inspection";

const props = defineProps<{ document?: boolean }>();
const photos = defineModel<InspectionSchema["AnomalyPhoto"][]>({ required: true });
const uploading = defineModel<boolean>("uploading", { required: true });
const error = ref("");
let active = true;
onScopeDispose(() => { active = false; });

async function upload(event: Event) {
  const field = event.target as HTMLInputElement;
  const files = Array.from(field.files ?? []);
  field.value = "";
  if (uploading.value) return;
  uploading.value = true;
  error.value = "";
  try {
    for (const file of files) {
      const category = props.document ? "HAZARD_DOCUMENT" : "PHOTO";
      const result = await uploadFile(file, category);
      if (!active) return;
      if (!result.id || result.category !== category || (!props.document && !result.mimeType?.startsWith("image/"))) {
        throw new Error("未取得有效照片回执。");
      }
      photos.value = [...photos.value, { fileId: result.id }];
    }
  } catch (reason) {
    if (active) error.value = errorMessage(reason);
  } finally {
    if (active) uploading.value = false;
  }
}
</script>

<template>
  <div class="inspection-stack">
    <label>{{ props.document ? "方案或评估原件" : "现场照片" }} <input
      type="file"
      multiple
      :accept="props.document ? 'application/pdf,image/jpeg,image/png' : 'image/jpeg,image/png,image/webp'"
      :disabled="uploading"
      @change="upload"
    ></label>
    <span
      v-if="uploading"
      role="status"
    >照片上传中，请稍候…</span>
    <span
      v-if="error"
      role="alert"
    >{{ error }}</span>
    <div class="inspection-line">
      <button
        v-for="(photo, i) in photos"
        :key="photo.fileId"
        type="button"
        :disabled="uploading"
        @click="photos = photos.filter((_, index) => index !== i)"
      >
        移除待提交附件 {{ i + 1 }}
      </button>
    </div>
  </div>
</template>
