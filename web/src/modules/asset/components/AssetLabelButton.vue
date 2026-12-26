<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, ref, watch } from "vue";
import { useRoute } from "vue-router";
import { useAuthStore } from "@/app/stores/auth";
import { createAssetLabels, type AssetLabelRequest } from "@/api/asset";
import { downloadFile } from "@/api/client";
import { availablePrintTemplates } from "@/api/print";
import { ApiError, httpStatus } from "@/api/problem";
import { usePrintJob } from "@/composables/use-print-job";
import { isAssetId } from "../use-ledger-filters";
import { useLabelAccess, validBatch, type LabelKind, type LabelTarget } from "../use-label-batch";

const props = defineProps<{ kind: LabelKind; items: LabelTarget[]; single?: boolean }>();
const auth = useAuthStore();
const route = useRoute();
const allowed = useLabelAccess(props.kind);
const equipment = computed(() => props.kind === "equipment");
const title = computed(() => equipment.value ? "设备码" : "位置码");
const valid = computed(() => allowed.value && validBatch(props.kind, props.items));
const dialog = ref<HTMLDialogElement>();
const opened = ref(false);
const option = ref<{ name: string; template: AssetLabelRequest["template"]; paper: AssetLabelRequest["paper"] }>();
const confirmed = ref(false);
const busy = ref(false);
const message = ref("");
const error = ref("");
const fileId = ref("");
const jobId = ref("");
const { poll, cancel } = usePrintJob();
let session: AbortController | undefined;

// 提交按钮被禁用或替换时，键盘焦点留在当前对话框内。
watch([message, error, busy], () => {
  const panel = dialog.value;
  if (panel?.open && !panel.contains(document.activeElement)) {
    panel.querySelector<HTMLElement>("[role=status], [role=alert], [data-action=download-labels]")?.focus();
  }
}, { flush: "post" });

function close() {
  cancel();
  session?.abort();
  session = undefined;
  dialog.value?.close();
  opened.value = false;
  confirmed.value = busy.value = false;
  option.value = undefined;
  jobId.value = fileId.value = error.value = message.value = "";
}
watch([() => auth.user, () => route.fullPath, () => props.items, allowed], close, { deep: true, flush: "sync" });
onBeforeUnmount(close);

function fail(reason: unknown, fallback: string) {
  message.value = "";
  const status = reason instanceof ApiError ? reason.status : undefined;
  if (status === httpStatus.forbidden) error.value = "当前账号权限不足，请核对制签和查看权限。";
  else if (status === httpStatus.notFound) error.value = fileId.value
    ? "文件不可用，可能已到期或查看范围已变。请核对权限后重新生成。"
    : "模板、对象或任务不可用，请关闭后刷新并重新选择。";
  else if (status === httpStatus.unprocessableContent)
    error.value = "请核对所选对象、批量数量和已发布模板的纸型。";
  else error.value = fallback;
  fileId.value = "";
}

async function open() {
  if (!valid.value || opened.value) return;
  const current = session = new AbortController();
  opened.value = busy.value = true;
  message.value = "正在读取已发布模板…";
  await nextTick();
  if (current !== session) return;
  dialog.value?.showModal();
  try {
    const docType = equipment.value ? "EQUIPMENT" : "ASSET_LOCATION";
    const template = equipment.value ? "EQUIP_LABEL" : "LOC_LABEL";
    const result = await availablePrintTemplates(docType);
    if (current !== session) return;
    const matches = result.filter((item) => item.code === template);
    const match = matches[0];
    message.value = "";
    if (matches.length !== 1 || !match || match.docType !== docType || match.enabled !== true
      || !isAssetId(match.currentVersionId) || !match.name?.trim()
      || (match.paper !== "LABEL_60X40" && match.paper !== "LABEL_100X70")) {
      error.value = "未配置唯一可用的已发布模板，请联系模板管理员核对模板和纸型。";
      return;
    }
    option.value = { template, name: match.name, paper: match.paper };
  } catch (reason) {
    if (current === session) fail(reason, "模板读取失败，请关闭后重试。");
  } finally {
    if (current === session) busy.value = false;
  }
}

async function generate() {
  const current = session;
  if (!current || !valid.value || !confirmed.value || !option.value || busy.value || jobId.value) return;
  busy.value = true;
  message.value = "正在提交…";
  error.value = "";
  try {
    const { template, paper } = option.value;
    const result = await createAssetLabels({ template, paper, docIds: props.items.map((item) => item.id) }, current.signal);
    if (current !== session) return;
    if (!isAssetId(result.id)) throw new Error();
    jobId.value = result.id;
    message.value = "正在生成 PDF，请保持窗口打开。";
    void poll(result.id, (job) => {
      if (job.id !== jobId.value) throw new Error();
      if (job.status === "RUNNING") return;
      if (job.status === "DONE" && isAssetId(job.fileId)) {
        fileId.value = job.fileId;
        message.value = "PDF 已生成，仅本人可在有效期内下载。";
      } else if (job.status === "FAILED") {
        fail(undefined, "标签生成失败，请核对对象和模板后重新生成。");
      } else throw new Error();
    }, (reason) => fail(reason, "无法核对生成结果，请稍后再试。"));
  } catch (reason) {
    if (current === session) fail(reason, "未能确认是否提交成功，请核实后再试。");
  } finally {
    if (current === session) busy.value = false;
  }
}

async function download() {
  const current = session;
  const file = fileId.value;
  if (!current || !valid.value || !isAssetId(file) || busy.value) return;
  busy.value = true;
  try {
    await downloadFile("/api/v1/file/files/" + file + "/content", title.value + "标签.pdf", {
      signal: current.signal,
      stillCurrent: () => current === session && valid.value && fileId.value === file,
      validate: async (blob) => {
        if (blob.type !== "application/pdf" || await blob.slice(0, 5).text() !== "%PDF-") throw new Error();
      },
    });
  } catch (reason) {
    if (current === session) fail(reason, "下载失败，未保存文件。请检查网络或重新生成。");
  } finally {
    if (current === session) busy.value = false;
  }
}
</script>

<template>
  <el-button
    v-if="allowed"
    class="label-trigger"
    :data-action="'label-' + kind + (single ? '-single' : '')"
    :disabled="!valid"
    @click="open"
  >
    {{ single ? '制作' : '批量制作' }}{{ title }}{{ single ? '' : '（' + items.length + '）' }}
  </el-button>
  <dialog
    v-if="opened"
    ref="dialog"
    data-page-code="asset.label.print"
    :aria-label="'制作' + title"
    @cancel.prevent="close"
  >
    <header class="tool-heading">
      <h2>制作{{ title }} · {{ items.length }} 张</h2>
      <el-button @click="close">
        关闭
      </el-button>
    </header>
    <p>按以下顺序每页一张。{{ equipment ? '使用永久设备编码，只附打印时的在装位号。' : '使用位置内部编码，位号仅作标识。' }}</p>
    <ol aria-label="制签顺序">
      <li
        v-for="item in items"
        :key="item.id"
      >
        <strong class="font-mono">{{ item.code }}</strong>
        {{ item.name }}
        <span v-if="item.tag">{{ equipment ? '当前位号' : '位号' }} <span class="font-mono">{{ item.tag }}</span></span>
      </li>
    </ol>
    <label v-if="option">
      <input
        v-model="confirmed"
        type="radio"
        :value="true"
        :disabled="busy || !!jobId"
      >
      <span>已发布 · {{ option.name }}（{{ option.paper === 'LABEL_60X40' ? '60 × 40' : '100 × 70' }} mm）</span>
    </label>
    <p
      v-if="message"
      tabindex="-1"
      role="status"
    >
      {{ message }}
    </p>
    <p
      v-if="error"
      tabindex="-1"
      class="tool-error"
      role="alert"
    >
      {{ error }}
    </p>
    <el-button
      v-if="option && !jobId && !error"
      type="primary"
      data-action="generate-labels"
      :disabled="!confirmed || busy"
      @click="generate"
    >
      生成标签 PDF
    </el-button>
    <el-button
      v-if="fileId"
      type="primary"
      data-action="download-labels"
      :loading="busy"
      @click="download"
    >
      下载 PDF
    </el-button>
  </dialog>
</template>

<style scoped>
.label-trigger:disabled, dialog .el-button:disabled { background: var(--c-surface-2); color: var(--c-text-2); border-color: var(--c-line); }
dialog .el-button { transition: none; }
dialog { width: min(540px, 94vw); max-height: 90dvh; padding: 18px; border: 1px solid var(--c-line-strong); border-radius: 4px; background: var(--c-surface); color: var(--c-text); font: 14px/1.6 var(--font-body); overflow-wrap: anywhere; text-align: left; }
dialog::backdrop { background: rgb(28 29 26 / 38%); }
h2 { margin: 0; font-size: 18px; }
ol { max-height: 35dvh; overflow: auto; padding: 0 8px 0 36px; background: var(--c-surface-2); }
li { padding: 9px 0; border-bottom: 1px solid var(--c-line); }
li > span { color: var(--c-text-2); display: inline-block; max-width: 100%; }
strong { margin-right: 8px; }
label { display: flex; align-items: center; gap: 8px; padding: 10px; border: 1px solid var(--c-line-strong); border-radius: 3px; cursor: pointer; margin-bottom: 14px; }
input { accent-color: var(--c-ink); flex-shrink: 0; }
</style>
