<script setup lang="ts">
import { onBeforeUnmount, ref } from "vue";
import {
  availablePrintTemplates,
  createPrintPdf,
  getPrintJob,
  renderPrintHtml,
  type PrintTemplate,
} from "@/api/print";
import { downloadFile } from "@/api/client";
import { errorMessage } from "@/api/problem";
import type { components } from "@/api/generated/schema";
const props = defineProps<{ docType: string; docIds: string[] }>();
const opened = ref(false),
  busy = ref(false),
  error = ref("");
const templates = ref<PrintTemplate[]>([]),
  selected = ref("");
const job = ref<components["schemas"]["PrintJobView"]>();
let timer: ReturnType<typeof setTimeout> | undefined;
let frame: HTMLIFrameElement | undefined;
let generation = 0;
function cleanup(): void {
  generation++;
  busy.value = false;
  clearTimeout(timer);
  frame?.remove();
  frame = undefined;
}
onBeforeUnmount(cleanup);
async function execute(action: (current: number) => Promise<void>): Promise<void> {
  const current = generation;
  busy.value = true;
  error.value = "";
  try {
    await action(current);
  } catch (failure) {
    if (current === generation) error.value = errorMessage(failure);
  } finally {
    if (current === generation) busy.value = false;
  }
}
function open(): void {
  opened.value = true;
  job.value = undefined;
  cleanup();
  void execute(async (current) => {
    const result = await availablePrintTemplates(props.docType);
    if (current !== generation) return;
    templates.value = result;
    selected.value = templates.value[0]?.code ?? "";
  });
}
async function poll(id: string, current: number): Promise<void> {
  try {
    const result = await getPrintJob(id);
    if (current !== generation || !opened.value) return;
    job.value = result;
    if (opened.value && job.value.status === "RUNNING")
      timer = setTimeout(() => void poll(id, current), 2000);
  } catch (failure) {
    if (current === generation) error.value = errorMessage(failure);
  }
}
function pdf(): void {
  void execute(async (current) => {
    const result = await createPrintPdf(selected.value, props.docIds);
    if (current !== generation || !opened.value) return;
    job.value = result;
    if (job.value.id) await poll(job.value.id, current);
  });
}
function browserPrint(): void {
  void execute(async (current) => {
    const id = props.docIds[0];
    if (!id) return;
    const html = await renderPrintHtml(selected.value, id);
    if (current !== generation || !opened.value) return;
    frame?.remove();
    frame = document.createElement("iframe");
    frame.title = "打印票面";
    frame.style.cssText = "position:fixed;width:0;height:0;border:0";
    frame.setAttribute("sandbox", "allow-same-origin allow-modals");
    frame.srcdoc = html.replace(
      /<head>/i,
      "<head><meta http-equiv=\"Content-Security-Policy\" content=\"default-src 'none'; img-src data:; style-src 'unsafe-inline'\">",
    );
    frame.onload = () => {
      frame?.contentWindow?.focus();
      frame?.contentWindow?.print();
    };
    document.body.append(frame);
  });
}
function download(): void {
  if (job.value?.fileId)
    void execute(() =>
      downloadFile(`/api/v1/file/files/${job.value!.fileId}/content`, "print.pdf"),
    );
}
function close(): void {
  opened.value = false;
  job.value = undefined;
  cleanup();
}
</script>
<template>
  <button
    type="button"
    data-action="open-print"
    :disabled="docIds.length === 0 || busy"
    @click="open"
  >
    打印
  </button>
  <dialog
    :open="opened"
    class="print-dialog"
    aria-label="打印单据"
  >
    <header>
      <h2>打印单据</h2>
      <button
        type="button"
        aria-label="关闭打印"
        @click="close"
      >
        关闭
      </button>
    </header>
    <p
      v-if="error"
      role="alert"
    >
      {{ error }}
    </p>
    <label>模板<select
      v-model="selected"
      :disabled="busy"
    >
      <option
        v-for="template in templates"
        :key="template.code"
        :value="template.code"
      >
        {{ template.name }}
      </option>
    </select></label>
    <div class="tool-toolbar">
      <button
        type="button"
        :disabled="busy || !selected || docIds.length !== 1"
        @click="browserPrint"
      >
        浏览器打印
      </button><button
        type="button"
        data-action="create-pdf"
        :disabled="busy || !selected || job?.status === 'RUNNING'"
        @click="pdf"
      >
        生成 PDF
      </button><button
        v-if="job?.fileId"
        type="button"
        data-action="download-pdf"
        :disabled="busy"
        @click="download"
      >
        下载 PDF
      </button>
    </div>
    <p
      v-if="job"
      class="font-mono"
    >
      {{ job.status }}
    </p>
  </dialog>
</template>
<style scoped>
.print-dialog {
  position: fixed;
  inset: 15% auto auto 50%;
  transform: translateX(-50%);
  width: min(460px, 94vw);
  max-height: 75vh;
  overflow: auto;
  z-index: 1000;
  border: 1px solid var(--c-border);
  border-radius: 4px;
  background: var(--c-surface);
  padding: 20px;
}
.print-dialog header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.print-dialog label {
  display: grid;
  gap: 8px;
  margin: 16px 0;
}
.print-dialog h2 {
  font-size: 18px;
}
</style>
