<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useQuery } from "@tanstack/vue-query";
import {
  importDefinitions,
  createImport,
  confirmImport,
  importJob,
  type ImportJob,
} from "@/api/imports";
import { uploadFile, downloadFile } from "@/api/client";
import { errorMessage } from "@/api/problem";
const definitions = useQuery({ queryKey: ["imports", "defs"], queryFn: importDefinitions });
const code = ref("");
const params = ref<Record<string, string>>({});
const workbook = ref<File>();
const attachments = ref<File[]>([]);
const attachmentCategory = ref("");
const job = ref<ImportJob>();
const busy = ref(false);
const error = ref("");
const selected = computed(() => definitions.data.value?.find((item) => item.code === code.value));
watch(code, () => {
  params.value = {};
  job.value = undefined;
  error.value = "";
  attachments.value = [];
  attachmentCategory.value = selected.value?.attachmentCategories?.[0] ?? "";
});
const columns = computed(() => Object.keys(job.value?.preview?.[0]?.values ?? {}));
function pickWorkbook(event: Event): void {
  workbook.value = (event.target as HTMLInputElement).files?.[0];
}
function pickAttachments(event: Event): void {
  attachments.value = Array.from((event.target as HTMLInputElement).files ?? []);
}
async function perform(action: () => Promise<void>): Promise<void> {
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
function template(): void {
  void perform(async () => {
    const query = new URLSearchParams(params.value);
    await downloadFile(
      `/api/v1/imports/defs/${encodeURIComponent(code.value)}/template?${query}`,
      `${code.value}-template.xlsx`,
    );
  });
}
function validate(): void {
  void perform(async () => {
    if (!workbook.value) throw new Error("请选择导入工作簿");
    const source = await uploadFile(workbook.value, "IMPORT");
    if (!source.id) throw new Error("上传结果无效");
    const uploaded = [];
    for (const file of attachments.value) {
      if (!attachmentCategory.value) throw new Error("导入定义未提供附件分类");
      const value = await uploadFile(file, attachmentCategory.value);
      uploaded.push({ fileId: value.id, category: attachmentCategory.value });
    }
    job.value = await createImport({
      defCode: code.value,
      sourceFileId: source.id,
      params: params.value,
      attachments: uploaded,
    });
  });
}
function confirm(): void {
  void perform(async () => {
    if (job.value?.id) job.value = await confirmImport(job.value.id, job.value.version ?? 0);
  });
}
function refresh(): void {
  void perform(async () => {
    if (job.value?.id) job.value = await importJob(job.value.id);
  });
}
function errors(): void {
  void perform(async () => {
    if (job.value?.id)
      await downloadFile(`/api/v1/imports/jobs/${job.value.id}/errors`, "import-errors.xlsx");
  });
}
function result(): void {
  void perform(async () => {
    if (job.value?.resultFileId)
      await downloadFile(
        `/api/v1/file/files/${job.value.resultFileId}/content`,
        "import-result.xlsx",
      );
  });
}
</script>
<template>
  <section
    class="tool-page"
    data-page-code="imports"
  >
    <header class="tool-heading">
      <h1 class="page-heading">
        导入任务
      </h1>
      <el-button
        :loading="definitions.isFetching.value"
        @click="definitions.refetch()"
      >
        刷新定义
      </el-button>
    </header>
    <el-alert
      v-if="error || definitions.error.value"
      type="error"
      :closable="false"
      :title="error || errorMessage(definitions.error.value)"
    />
    <el-form
      label-position="top"
      class="tool-form"
    >
      <el-form-item label="导入定义">
        <el-select
          v-model="code"
          filterable
          aria-label="导入定义"
        >
          <el-option
            v-for="def in definitions.data.value"
            :key="def.code"
            :value="def.code ?? ''"
            :label="`${def.code} · ${def.name}`"
          />
        </el-select>
      </el-form-item>
      <el-form-item
        v-for="param in selected?.params"
        :key="param.code"
        :label="param.name"
        :required="param.required"
      >
        <el-switch
          v-if="param.type === 'BOOLEAN'"
          :model-value="params[param.code ?? ''] === 'true'"
          @update:model-value="
            (v: boolean | string | number) => (params[param.code ?? ''] = String(v))
          "
        /><el-date-picker
          v-else-if="param.type === 'DATE'"
          v-model="params[param.code ?? '']"
          value-format="YYYY-MM-DD"
        /><el-input
          v-else
          v-model="params[param.code ?? '']"
          :aria-label="param.name"
          :placeholder="param.description"
        />
      </el-form-item>
      <el-form-item label="工作簿">
        <input
          type="file"
          accept=".xlsx"
          aria-label="导入工作簿"
          :disabled="busy"
          @change="pickWorkbook"
        >
      </el-form-item>
      <el-form-item
        v-if="selected?.attachmentCategories?.length"
        label="行附件"
      >
        <el-select
          v-model="attachmentCategory"
          aria-label="附件分类"
        >
          <el-option
            v-for="category in selected.attachmentCategories"
            :key="category"
            :value="category"
            :label="category"
          />
        </el-select>
        <input
          type="file"
          multiple
          aria-label="导入行附件"
          :disabled="busy"
          @change="pickAttachments"
        >
      </el-form-item>
    </el-form>
    <div class="tool-toolbar">
      <el-button
        :disabled="!code || busy"
        @click="template"
      >
        下载模板
      </el-button><el-button
        type="primary"
        :disabled="!code || !workbook"
        :loading="busy"
        @click="validate"
      >
        预校验
      </el-button><el-button
        v-if="job"
        :disabled="busy"
        @click="refresh"
      >
        刷新任务
      </el-button><el-button
        v-if="job?.availableActions?.some((a) => a.code === 'confirm')"
        :loading="busy"
        @click="confirm"
      >
        确认导入
      </el-button><el-button
        v-if="job?.errorFileId"
        :disabled="busy"
        @click="errors"
      >
        下载错误行
      </el-button><el-button
        v-if="job?.resultFileId"
        :disabled="busy"
        @click="result"
      >
        下载结果
      </el-button>
    </div>
    <template v-if="job">
      <dl class="tool-summary">
        <div>
          <dt>状态</dt>
          <dd>{{ job.statusName }}</dd>
        </div>
        <div>
          <dt>总行数</dt>
          <dd>{{ job.totalRows }}</dd>
        </div>
        <div>
          <dt>错误行</dt>
          <dd>{{ job.errorRows }}</dd>
        </div>
        <div>
          <dt>新增 / 更新 / 失败</dt>
          <dd>{{ job.createdRows }} / {{ job.updatedRows }} / {{ job.failedRows }}</dd>
        </div>
      </dl>
      <el-table :data="job.preview ?? []">
        <el-table-column
          prop="sheetName"
          label="工作表"
          width="120"
        /><el-table-column
          prop="rowNumber"
          label="行号"
          width="80"
        /><el-table-column
          v-for="column in columns"
          :key="column"
          :label="column"
          min-width="140"
        >
          <template #default="scope">
            {{ scope.row.values?.[column] }}
          </template>
        </el-table-column>
      </el-table>
    </template>
    <el-empty
      v-else-if="definitions.data.value?.length === 0"
      description="没有可用的导入定义"
    />
  </section>
</template>
