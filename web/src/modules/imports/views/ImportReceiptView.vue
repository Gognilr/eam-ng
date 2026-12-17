<script setup lang="ts">
import { computed, ref, shallowRef, watch } from "vue";
import { useRoute } from "vue-router";
import { useAuthStore } from "@/app/stores/auth";
import { importJob, type ImportJob } from "@/api/imports";
import { ApiError, errorMessage } from "@/api/problem";
import { downloadFile } from "@/api/client";
import ImportReport from "../components/ImportReport.vue";
import { importReceiptId } from "../receipt-link";

const route = useRoute();
const auth = useAuthStore();
const id = computed(() => route.name === "import-receipt" ? importReceiptId(route.params.id) : undefined);
const generation = ref(0);
const state = shallowRef<ImportJob>();
const loading = ref(false);
const downloading = ref(false);
const failure = ref("");
const denied = (error: unknown) => error instanceof ApiError && [401, 403, 404].includes(error.status);

watch([id, () => auth.user, generation], async ([current, user], _, onCleanup) => {
  let valid = true;
  onCleanup(() => { valid = false; });
  state.value = undefined;
  failure.value = "";
  loading.value = false;
  downloading.value = false;
  if (!current || !user?.id) return;
  loading.value = true;
  try {
    const result = await importJob(current);
    if (!valid) return;
    if (result.id !== current || !result.defCode) throw new Error("回执与指定任务不一致。");
    state.value = result;
  } catch (error) {
    if (valid) failure.value = denied(error) ? "回执已不可访问。" : errorMessage(error);
  } finally {
    if (valid) loading.value = false;
  }
}, { immediate: true, deep: true, flush: "sync" });

async function download(kind: "errors" | "result"): Promise<void> {
  const receipt = state.value;
  if (!receipt || !id.value || downloading.value || loading.value) return;
  const target = kind === "errors" && receipt.errorFileId
    ? "/api/v1/imports/jobs/" + encodeURIComponent(id.value) + "/errors"
    : kind === "result" && receipt.resultFileId
      ? "/api/v1/file/files/" + encodeURIComponent(receipt.resultFileId) + "/content" : undefined;
  if (!target) return;
  downloading.value = true;
  failure.value = "";
  try {
    await downloadFile(target, "import-" + kind + ".xlsx");
  } catch (error) {
    if (state.value !== receipt) return;
    if (denied(error)) {
      state.value = undefined;
      failure.value = "回执已不可访问。";
    } else failure.value = errorMessage(error);
  } finally {
    if (state.value === receipt || state.value === undefined) downloading.value = false;
  }
}
</script>

<template>
  <section class="tool-page">
    <header class="tool-heading">
      <h1 class="page-heading">
        导入回执
      </h1>
      <router-link :to="{ name: 'imports' }">
        返回导入中心
      </router-link>
    </header>
    <p
      v-if="loading"
      role="status"
    >
      正在向服务器核对这笔导入…
    </p>
    <p
      v-if="failure"
      class="tool-error"
      role="alert"
    >
      {{ failure }}
    </p>
    <el-button
      v-if="failure && !state"
      @click="generation++"
    >
      重新读取
    </el-button>
    <template v-if="state">
      <p>任务号 <span class="font-mono">{{ state.id }}</span> · {{ state.defCode }}</p>
      <ImportReport
        :job="state"
        :disabled="downloading"
        file-name=""
        scope=""
        read-only
        @refresh="generation++"
        @errors="download('errors')"
        @result="download('result')"
      />
    </template>
  </section>
</template>

<style scoped>
.tool-page { grid-template-columns: minmax(0, 1fr); }
p { overflow-wrap: anywhere; }
</style>
