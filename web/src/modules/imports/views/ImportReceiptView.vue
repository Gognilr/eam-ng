<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from "vue";
import { flattenMenuTree } from "@/app/router";
import { useRoute } from "vue-router";
import { useAuthStore } from "@/app/stores/auth";
import { importJob, type ImportJob } from "@/api/imports";
import { ApiError, errorMessage } from "@/api/problem";
import { downloadFile } from "@/api/client";
import ImportReport from "../components/ImportReport.vue";
import { importReceiptId } from "../receipt-link";
import { requireImportWorkbook } from "../workbook-download";

const route = useRoute();
const auth = useAuthStore();
const returnLabel = computed(() => flattenMenuTree(auth.user?.menus)
  .find(item => item.routePath === "/imports")?.name || "导入任务");
const id = computed(() => route.name === "import-receipt" ? importReceiptId(route.params.id) : undefined);
const generation = ref(0);
const state = shallowRef<ImportJob>();
const loading = ref(false);
const downloading = ref(false);
const failure = ref("");
let downloadController: AbortController | undefined;
const denied = (error: unknown) => error instanceof ApiError && [401, 403, 404].includes(error.status);

watch([id, () => auth.user, generation], async ([current, user], _, onCleanup) => {
  let valid = true;
  onCleanup(() => { valid = false; });
  downloadController?.abort();
  downloadController = undefined;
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

onBeforeUnmount(() => { downloadController?.abort(); });

async function download(kind: "errors" | "result"): Promise<void> {
  const receipt = state.value;
  const user = auth.user;
  const receiptId = id.value;
  if (!receipt || !receiptId || receipt.id !== receiptId || !user?.id || downloading.value || loading.value) return;
  const target = kind === "errors" && receipt.errorFileId
    ? "/api/v1/imports/jobs/" + encodeURIComponent(receiptId) + "/errors"
    : kind === "result" && receipt.resultFileId
      ? "/api/v1/file/files/" + encodeURIComponent(receipt.resultFileId) + "/content" : undefined;
  if (!target) return;
  const controller = new AbortController();
  downloadController = controller;
  const stillCurrent = () => downloadController === controller && !controller.signal.aborted
    && id.value === receiptId && state.value === receipt && auth.user === user;
  downloading.value = true;
  failure.value = "";
  try {
    await downloadFile(target, "import-" + kind + ".xlsx", {
      signal: controller.signal,
      stillCurrent,
      validate: requireImportWorkbook,
    });
  } catch (error) {
    if (!stillCurrent()) return;
    if (denied(error)) {
      state.value = undefined;
      failure.value = "回执已不可访问。";
    } else failure.value = errorMessage(error);
  } finally {
    if (downloadController === controller) {
      downloadController = undefined;
      downloading.value = false;
    }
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
        返回{{ returnLabel }}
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
