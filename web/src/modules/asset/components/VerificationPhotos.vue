<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref, watch } from "vue";
import { readVerificationPhoto, type VerificationRecord } from "@/api/asset-verification";
import { ApiError, httpStatus } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";
import { formatDateTime } from "@/utils/date-time";
import { isAssetId } from "../use-ledger-filters";

const props = defineProps<{ photos: VerificationRecord["photos"] }>();
const emit = defineEmits<{ recheck: [] }>();
const auth = useAuthStore();
const canvas = ref<HTMLCanvasElement>();
const visible = ref(false);
const activePhoto = ref<number>();
const issue = ref("");
let request: AbortController | undefined;

function clearPreview(): void {
  request?.abort();
  request = undefined;
  // 清零画布释放像素；图片不分配 object URL，现有 CSP 下也无需额外图像来源。
  if (canvas.value) {
    canvas.value.width = 0;
    canvas.value.height = 0;
  }
  visible.value = false;
  activePhoto.value = undefined;
  issue.value = "";
}

watch(() => auth.user, clearPreview, { deep: true, flush: "sync" });
onMounted(() => window.addEventListener("pagehide", clearPreview));
onBeforeUnmount(() => {
  window.removeEventListener("pagehide", clearPreview);
  clearPreview();
});

async function openPhoto(index: number): Promise<void> {
  clearPreview();
  const id = props.photos[index]?.fileId;
  if (!isAssetId(id) || !auth.can("asset:verify:review")) return;
  activePhoto.value = index;
  const current = new AbortController();
  request = current;
  try {
    const blob = await readVerificationPhoto(id, current.signal);
    if (request !== current || current.signal.aborted) return;
    const image = await createImageBitmap(blob);
    try {
      if (request !== current || current.signal.aborted || !canvas.value) return;
      const context = canvas.value.getContext("2d");
      if (!context) throw new Error("无法预览照片。");
      canvas.value.width = image.width;
      canvas.value.height = image.height;
      context.drawImage(image, 0, 0);
      visible.value = true;
    } finally {
      image.close();
    }
  } catch (error) {
    if (request !== current || current.signal.aborted) return;
    if (
      error instanceof ApiError &&
      (error.status === httpStatus.forbidden || error.status === httpStatus.notFound)
    ) {
      clearPreview();
      emit("recheck");
    } else {
      issue.value = "照片读取失败，请重新查看。";
    }
  }
}
</script>

<template>
  <section aria-label="现场铭牌照片">
    <h3>现场铭牌照片</h3>
    <p v-if="!photos.length">
      无铭牌照片
    </p>
    <ul
      v-else
      class="photos"
    >
      <li
        v-for="(photo, index) in photos"
        :key="photo.fileId"
      >
        <el-button @click="openPhoto(index)">
          查看照片 {{ index + 1 }}
        </el-button>
        <span>拍摄于 {{ formatDateTime(photo.capturedAt) }}</span>
      </li>
    </ul>
    <p
      v-if="issue"
      role="alert"
    >
      {{ issue }}
    </p>
    <div v-show="activePhoto !== undefined">
      <el-button
        text
        @click="clearPreview"
      >
        关闭预览
      </el-button>
      <canvas
        v-show="visible"
        ref="canvas"
        role="img"
        :aria-label="activePhoto === undefined ? undefined : '现场铭牌照片 ' + (activePhoto + 1)"
      />
      <p
        v-if="!visible && !issue"
        role="status"
      >
        正在读取照片…
      </p>
    </div>
  </section>
</template>

<style scoped>
.photos {
  display: grid;
  gap: 8px;
  padding: 0;
  list-style: none;
}
.photos li {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}
canvas {
  display: block;
  max-width: 100%;
  max-height: 65vh;
  object-fit: contain;
}
</style>
