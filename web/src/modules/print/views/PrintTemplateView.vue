<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { useQuery, useQueryClient } from "@tanstack/vue-query";
import type { components } from "@/api/generated/schema";
import {
  printTemplates,
  printTemplate,
  createPrintTemplate,
  createPrintDraft,
  savePrintVersion,
  publishPrintVersion,
  previewPrintVersion,
  type PrintTemplate,
  type PrintVersion,
} from "@/api/print";
import { errorMessage } from "@/api/problem";
import PrintVersionEditor from "../components/PrintVersionEditor.vue";
const queryClient = useQueryClient();
const list = useQuery({ queryKey: ["print", "templates"], queryFn: printTemplates });
const template = ref<PrintTemplate>();
const version = ref<PrintVersion>();
const requestedTemplateId = ref("");
const templateLoading = ref(false);
const error = ref("");
const busy = ref(false);
const preview = ref("");
const previewLoading = ref(false);
let previewRequest: AbortController | undefined;
const creating = ref(false);
const form = ref({ code: "", name: "", docType: "", paper: "A4", orientation: "PORTRAIT" });
const versions = computed(() => template.value?.versions ?? []);
function clearPreview(): void {
  previewRequest?.abort();
  previewRequest = undefined;
  previewLoading.value = false;
  preview.value = "";
}
watch(version, clearPreview, { flush: "sync" });
onBeforeUnmount(clearPreview);
async function execute(action: () => Promise<void>): Promise<void> {
  if (busy.value) return;
  clearPreview();
  busy.value = true;
  error.value = "";
  try {
    await action();
  } catch (failure) {
    error.value = errorMessage(failure);
  } finally {
    busy.value = false;
  }
}
async function select(id: string, versionId?: string): Promise<void> {
  const loaded = await printTemplate(id);
  if (loaded.id !== id) throw new Error("未取得与当前选择一致的打印模板，请重新读取。");
  template.value = loaded;
  version.value = versions.value.find((v) => v.id === versionId) ?? versions.value[0];
}
function open(id?: string): void {
  if (!id || busy.value) return;
  void execute(async () => {
    requestedTemplateId.value = id;
    // 详情还未确认或读取失败时，不能把上一个模板的预览、版本或按钮留在当前选择下。
    template.value = undefined;
    version.value = undefined;
    templateLoading.value = true;
    try {
      await select(id);
    } finally {
      templateLoading.value = false;
    }
  });
}
function create(): void {
  void execute(async () => {
    template.value = await createPrintTemplate(form.value);
    version.value = template.value.versions?.[0];
    creating.value = false;
    await queryClient.invalidateQueries({ queryKey: ["print", "templates"] });
  });
}
function draft(): void {
  void execute(async () => {
    if (template.value?.id) {
      const next = await createPrintDraft(template.value.id);
      await select(template.value.id, next.id);
    }
  });
}
function save(body: components["schemas"]["PrintVersionSaveRequest"]): void {
  void execute(async () => {
    if (!version.value?.id || !template.value) return;
    const updated = await savePrintVersion(version.value.id, body);
    template.value = { ...template.value, versions: versions.value.map((v) => v.id === updated.id ? updated : v) };
    version.value = updated;
  });
}
function publish(): void {
  void execute(async () => {
    if (version.value?.id && template.value?.id) {
      const published = await publishPrintVersion(version.value.id, version.value.version ?? 0);
      await select(template.value.id, published.id);
      await queryClient.invalidateQueries({ queryKey: ["print", "templates"] });
    }
  });
}
async function showPreview(): Promise<void> {
  const selected = version.value;
  const templateId = template.value?.id;
  if (busy.value || !selected?.id || !templateId) return;
  clearPreview();
  const request = new AbortController();
  previewRequest = request;
  previewLoading.value = true;
  error.value = "";
  try {
    const value = await previewPrintVersion(selected.id, request.signal);
    if (request.signal.aborted) return;
    // 已发布版不可变。草稿 HTML 接口只返回票面，需复核保存修订，不能把另一会话的新 HTML 与旧 CSS 拼在一起。
    if (selected.status !== "PUBLISHED") {
      const current = await printTemplate(templateId, request.signal);
      const saved = current.versions?.find((v) => v.id === selected.id);
      if (request.signal.aborted) return;
      if (selected.version === undefined || saved?.version !== selected.version) {
        throw new Error("预览期间版本已更新，请重新打开模板再预览。");
      }
    }
    preview.value = `<!doctype html><html><head><meta charset="utf-8"><meta http-equiv="Content-Security-Policy" content="default-src 'none'; img-src data:; style-src 'unsafe-inline'"><style>${selected.css ?? ""}</style></head><body>${value.html ?? ""}</body></html>`;
  } catch (failure) {
    if (!request.signal.aborted) error.value = errorMessage(failure);
  } finally {
    if (previewRequest === request) {
      previewRequest = undefined;
      previewLoading.value = false;
    }
  }
}
</script>
<template>
  <section
    class="tool-page"
    data-page-code="print.templates"
  >
    <header class="tool-heading">
      <h1 class="page-heading">
        打印模板
      </h1>
      <div>
        <el-button
          :disabled="busy"
          @click="list.refetch()"
        >
          刷新
        </el-button><el-button
          :disabled="busy"
          @click="creating = true"
        >
          新建模板
        </el-button>
      </div>
    </header>
    <el-alert
      v-if="error || list.error.value"
      type="error"
      :closable="false"
      :title="error || errorMessage(list.error.value)"
    />
    <div class="tool-split">
      <aside>
        <el-table
          v-loading="busy"
          :data="list.data.value ?? []"
          highlight-current-row
          @row-click="(row: PrintTemplate) => open(row.id)"
        >
          <el-table-column
            prop="code"
            label="模板编码"
          /><el-table-column
            prop="name"
            label="名称"
          /><el-table-column
            prop="docType"
            label="单据类型"
          />
        </el-table>
      </aside>
      <div class="tool-detail">
        <template v-if="template">
          <div class="tool-toolbar">
            <h2>{{ template.name }}</h2>
            <el-select
              :model-value="version?.id"
              aria-label="打印版本"
              :disabled="busy"
              @update:model-value="(id: string) => (version = versions.find((v) => v.id === id))"
            >
              <el-option
                v-for="v in versions"
                :key="v.id"
                :label="`${v.versionNo} · ${v.status}`"
                :value="v.id ?? ''"
              />
            </el-select><el-button
              v-if="template.availableActions?.includes('new-draft')"
              :disabled="busy"
              @click="draft"
            >
              新建草稿
            </el-button>
          </div>
          <PrintVersionEditor
            v-if="version"
            :version="version"
            :busy="busy || previewLoading"
            @save="save"
            @publish="publish"
            @preview="showPreview"
          /><iframe
            v-if="preview"
            :srcdoc="preview"
            sandbox=""
            title="打印票面预览"
            class="print-preview"
          />
        </template>
        <p
          v-else-if="templateLoading"
          role="status"
        >
          正在读取打印模板…
        </p>
        <el-empty
          v-else-if="requestedTemplateId"
          description="未能读取所选打印模板"
        >
          <el-button
            :disabled="busy"
            @click="open(requestedTemplateId)"
          >
            重试读取
          </el-button>
        </el-empty>
        <el-empty
          v-else
          description="选择打印模板"
        />
      </div>
    </div>
    <el-dialog
      v-model="creating"
      title="新建打印模板"
      width="min(560px, 94vw)"
    >
      <el-form label-position="top">
        <el-form-item label="编码">
          <el-input v-model="form.code" />
        </el-form-item><el-form-item label="名称">
          <el-input v-model="form.name" />
        </el-form-item><el-form-item label="单据类型">
          <el-input v-model="form.docType" />
        </el-form-item><el-form-item label="纸张">
          <el-select v-model="form.paper">
            <el-option
              v-for="paper in ['A4', 'A3', 'A5', 'LABEL_60X40', 'LABEL_100X70']"
              :key="paper"
              :value="paper"
              :label="paper"
            />
          </el-select>
        </el-form-item><el-form-item label="方向">
          <el-radio-group v-model="form.orientation">
            <el-radio-button value="PORTRAIT">
              纵向
            </el-radio-button><el-radio-button value="LANDSCAPE">
              横向
            </el-radio-button>
          </el-radio-group>
        </el-form-item>
      </el-form><template #footer>
        <el-button @click="creating = false">
          取消
        </el-button><el-button
          type="primary"
          :loading="busy"
          @click="create"
        >
          创建
        </el-button>
      </template>
    </el-dialog>
  </section>
</template>
<style scoped>
h2 {
  font-size: 18px;
  margin: 0;
}
.print-preview {
  width: 100%;
  height: 640px;
  border: 1px solid var(--c-line);
  background: white;
  margin-top: 20px;
}
</style>
