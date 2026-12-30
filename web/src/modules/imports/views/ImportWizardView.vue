<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useRoute } from "vue-router";
import { useQuery } from "@tanstack/vue-query";
import { listDictionaries } from "@/api/attr";
import { importDefinitions, type ImportClass } from "@/api/imports";
import { errorMessage } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";
import EquipmentImportOptions from "../components/EquipmentImportOptions.vue";
import ImportReport from "../components/ImportReport.vue";
import { forgetImportReceipt, importReceiptId, recentImportReceipt, rememberImportReceipt } from "../receipt-link";
import { criticalityDefinition, equipmentDefinition, useImportJob } from "../use-import-job";

const auth = useAuthStore();
const route = useRoute();
const recentReceipt = ref(recentImportReceipt(auth.user));
const revision = ref(0);
const definitions = useQuery({
  queryKey: computed(() => ["imports", "defs", auth.user?.id, revision.value]),
  enabled: computed(() => Boolean(auth.user?.id)),
  queryFn: importDefinitions,
  refetchOnMount: "always", refetchOnReconnect: false,
});
const code = ref("");
const selected = computed(() => definitions.data.value?.find((item) => item.code === code.value));
const registration = computed(() => code.value === "T09_SPECIAL_REGISTRATION");
const directory = useQuery({
  queryKey: computed(() => ["imports", "registration-kinds", auth.user?.id, revision.value]),
  queryFn: listDictionaries,
  enabled: computed(() => !!auth.user?.id && registration.value),
  staleTime: 0, gcTime: 0,
});
const kinds = computed(() => directory.isSuccess.value && !directory.isFetching.value && !directory.isPaused.value
  ? directory.data.value?.find(d => d.code === "SE_CATALOG")?.items?.filter(i => i.enabled && !i.parentCode && i.code) ?? []
  : []);
const equipment = computed(() => code.value === equipmentDefinition);
const criticality = computed(() => code.value === criticalityDefinition);
const hasMode = computed(() => equipment.value || criticality.value);
// 导入定义声明的设备子类必须来自当前授权树，不要求用户手工抄 UUID。
const classPicker = computed(() => equipment.value || selected.value?.params?.some((param) =>
  param.code === "classId" && param.required && param.type === "UUID",
));
const otherFields = computed(() => equipment.value ? [] : selected.value?.params?.filter(
  (param) => (!classPicker.value || param.code !== "classId")
    && (!criticality.value || (param.code !== "mode" && param.code !== "batchCode")),
));
const equipmentClass = ref<ImportClass>();
const mode = ref("");
const batch = ref("");
const params = ref<Record<string, string>>({});
const workbook = ref<File>();
const attachments = ref<File[]>([]);
const category = ref("");
const fileKey = ref(0);
const batchInvalid = computed(() => mode.value === "INITIAL" && !/^[A-Za-z0-9_.\p{Script=Han}-]{1,64}$/u.test(batch.value));
const assessmentParams = computed(() => selected.value?.params?.some((p) => p.code === "mode" && p.type === "CODE")
  && selected.value.params.some((p) => p.code === "batchCode" && p.type === "TEXT"));
const ready = computed(() => {
  if (!selected.value || !definitions.isSuccess.value || definitions.isPaused.value) return false;
  if (classPicker.value && !equipmentClass.value?.id) return false;
  if (criticality.value && !assessmentParams.value) return false;
  if (registration.value && (!kinds.value.some(k => k.code === params.value.kindCode)
    || (params.value.mode === "INITIAL" && !params.value.batchCode?.trim()))) return false;
  if (hasMode.value && (!mode.value || batchInvalid.value)) return false;
  return !otherFields.value?.some((field) => field.required && !params.value[field.code ?? ""]?.trim());
});
const scope = computed(() => {
  if (criticality.value) {
    const kind = mode.value === "INITIAL" ? "同批首建 · T07 批次 " + batch.value : "按永久设备编码追加评估";
    return [selected.value?.name, kind].join(" · ");
  }
  if (code.value === "T13_BOM") return ["配件清单", params.value.ownerType === "MODEL" ? "型号" : "设备",
    params.value.batchCode ? "本人原批次 " + params.value.batchCode : "按原归属及版本"].join(" · ");
  if (!equipment.value) return [selected.value?.name ?? code.value, equipmentClass.value?.name,
    params.value.kindCode, params.value.batchCode].filter(Boolean).join(" · ");
  const kind = mode.value === "INITIAL" ? "建库批次 " + batch.value : "按设备编码更新";
  return [equipmentClass.value?.name, equipmentClass.value?.code, kind].filter(Boolean).join(" · ");
});
const input = computed(() => {
  const values: Record<string, string> = {};
  if (classPicker.value) values.classId = equipmentClass.value?.id ?? "";
  if (hasMode.value) {
    values.mode = mode.value;
    if (mode.value === "INITIAL") values.batchCode = batch.value;
  }
  Object.assign(values, params.value);
  return {
    defCode: code.value, params: values, workbook: workbook.value,
    attachments: attachments.value, category: category.value,
  };
});
const {
  job, active, readbackId, error, reviewNote, fieldError,
  template, validate, update, errors, result, reset,
} = useImportJob(input, (id) => {
  rememberImportReceipt(auth.user, id);
  recentReceipt.value = recentImportReceipt(auth.user);
});
const busy = computed(() => Boolean(active.value) || definitions.isFetching.value);
const locked = computed(() => busy.value || Boolean(readbackId.value) || job.value?.status === "IMPORTING");

const originalId = computed(() => selected.value && route.query.definition === selected.value.code
  && [equipmentDefinition, "T10_PIPELINE"].includes(code.value) ? importReceiptId(route.query.resume) : undefined);
function resume() {
  if (!originalId.value || locked.value || workbook.value || job.value) return;
  // 只读回执本身不开放写操作。重新进入导入向导后，先由原人取回原任务。
  readbackId.value = originalId.value;
  void update("refresh");
}
function clearFiles(): void {
  workbook.value = undefined;
  attachments.value = [];
  fileKey.value++;
}
watch([equipmentClass, mode, batch, params], clearFiles, { deep: true, flush: "sync" });
watch(mode, () => { batch.value = ""; }, { flush: "sync" });
watch(code, () => {
  equipmentClass.value = undefined;
  mode.value = "";
  params.value = {};
  category.value = selected.value?.attachmentCategories?.[0] ?? "";
  clearFiles();
}, { flush: "sync" });
watch(() => auth.user, (user, previous) => {
  revision.value++;
  forgetImportReceipt(previous);
  forgetImportReceipt(user);
  recentReceipt.value = undefined;
  code.value = "";
  reset();
}, { deep: true, flush: "sync" });
watch(selected, (current, previous) => {
  if (previous && current !== previous && current?.code === previous.code) code.value = "";
});
watch([definitions.isError, definitions.data], () => {
  if (definitions.isError.value || !selected.value) code.value = "";
});
const unavailable = ref(false);
watch([definitions.data, () => route.query.definition], ([rows, requested]) => {
  if (!rows || typeof requested !== "string") return;
  const match = rows.find(row => row.code === requested);
  unavailable.value = !match;
  if (!code.value && match?.code) code.value = match.code;
}, { immediate: true });
watch(() => params.value.mode, () => {
  if (registration.value && params.value.mode !== "INITIAL") delete params.value.batchCode;
});
watch(() => params.value.ownerType, () => {
  if (params.value.ownerType === "MODEL") delete params.value.batchCode;
});
function pickWorkbook(event: Event): void {
  workbook.value = (event.target as HTMLInputElement).files?.[0];
}
function pickAttachments(event: Event): void {
  attachments.value = Array.from((event.target as HTMLInputElement).files ?? []);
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
        :disabled="locked"
        @click="definitions.refetch()"
      >
        刷新定义
      </el-button>
    </header>
    <p v-if="recentReceipt && recentReceipt !== job?.id && !readbackId">
      <router-link :to="{ name: 'import-receipt', params: { id: recentReceipt } }">
        查看上次确认的导入回执
      </router-link>
    </p>
    <p
      v-if="definitions.isPaused.value"
      role="alert"
      class="tool-error"
    >
      网络已断开，恢复连接后请刷新定义。
    </p>
    <p
      v-else-if="definitions.error.value"
      role="alert"
      class="tool-error"
    >
      {{ errorMessage(definitions.error.value) }} 请刷新定义后重试。
    </p>
    <p
      v-else-if="definitions.isPending.value"
      role="status"
    >
      正在读取导入定义…
    </p>
    <p
      v-else-if="!definitions.data.value?.length"
      role="status"
    >
      当前账号没有可用的导入定义，请联系管理员核对授权后刷新。
    </p>
    <template v-else>
      <div
        v-if="originalId && !job && !workbook && !readbackId"
        class="tool-toolbar"
      >
        <span>请核对原建库任务 {{ originalId }}</span>
        <el-button
          :disabled="locked"
          @click="resume"
        >
          重新读取原预览
        </el-button>
      </div>
      <section
        v-if="!job || workbook"
        class="panel setup"
      >
        <div class="tool-heading">
          <h2>1 · 准备工作簿</h2>
          <el-button
            :disabled="!ready || locked"
            :loading="active === 'template'"
            @click="template"
          >
            下载模板
          </el-button>
        </div>
        <el-form
          label-position="top"
          class="settings"
          @submit.prevent
        >
          <el-form-item
            label="导入定义"
            required
            :error="fieldError('defCode')"
          >
            <el-select
              v-model="code"
              filterable
              aria-label="导入定义"
              :disabled="locked"
              placeholder="请选择导入定义"
            >
              <el-option
                v-for="def in definitions.data.value"
                :key="def.code"
                :value="def.code ?? ''"
                :label="def.code + ' · ' + def.name"
              />
            </el-select>
          </el-form-item>
          <p
            v-if="unavailable && !selected"
            role="alert"
          >
            未取得所选导入定义，请核对本机配置和当前账号权限。
          </p>
          <p
            v-if="registration && !directory.isFetching.value && !kinds.length"
            role="alert"
          >
            未取得启用的特种设备种类，请核对目录与权限。
          </p>
          <p v-if="code === 'T10_PIPELINE'">
            选择已发布管道模板的子类，填写装置、单元和新位置编码。以管线号作位号，送审后由原人确认建位和建档。
          </p>
          <p v-if="code === 'T13_BOM'">
            设备和型号分别建表。维护请填父版本，更新还需原明细版本。空数量不按零处理，编码不代表库存。
          </p>
          <EquipmentImportOptions
            v-if="classPicker || (criticality && assessmentParams)"
            :key="code"
            v-model="equipmentClass"
            v-model:mode="mode"
            v-model:batch="batch"
            :criticality="criticality"
            :equipment="equipment"
            :disabled="locked"
            :batch-invalid="batchInvalid"
            :field-error="fieldError"
          />
          <el-form-item
            v-for="param in otherFields"
            :key="param.code"
            :label="param.name"
            :required="param.required"
            :error="fieldError(param.code ?? '')"
          >
            <el-select
              v-if="registration && param.code === 'kindCode'"
              v-model="params.kindCode"
              :disabled="locked || !kinds.length"
            >
              <el-option
                v-for="kind in kinds"
                :key="kind.code"
                :value="kind.code ?? ''"
                :label="kind.name"
              />
            </el-select>
            <el-select
              v-else-if="code === 'T13_BOM' && param.code === 'ownerType'"
              v-model="params.ownerType"
              :disabled="locked"
            >
              <el-option
                label="设备"
                value="EQUIPMENT"
              />
              <el-option
                label="型号"
                value="MODEL"
              />
            </el-select>
            <el-select
              v-else-if="param.code === 'mode' && code === 'T09_SPECIAL_REGISTRATION'"
              v-model="params.mode"
              :disabled="locked"
            >
              <el-option
                label="同批首次登记"
                value="INITIAL"
              />
              <el-option
                label="按永久设备编码登记或更新"
                value="UPDATE"
              />
            </el-select>
            <el-switch
              v-else-if="param.type === 'BOOLEAN'"
              :model-value="params[param.code ?? ''] === 'true'"
              :aria-label="param.name"
              :disabled="locked"
              @update:model-value="(v: boolean | string | number) => (params[param.code ?? ''] = String(v))"
            />
            <el-date-picker
              v-else-if="param.type === 'DATE'"
              v-model="params[param.code ?? '']"
              :disabled="locked"
              value-format="YYYY-MM-DD"
            />
            <el-input
              v-else
              v-model="params[param.code ?? '']"
              :aria-label="param.name"
              :placeholder="param.description"
              :disabled="locked || (param.code === 'batchCode' && (params.ownerType === 'MODEL' || (registration && params.mode !== 'INITIAL')))"
            />
          </el-form-item>
        </el-form>
        <p
          v-if="criticality && !assessmentParams"
          role="alert"
          class="tool-error"
        >
          评估模板参数不完整，请刷新定义后重新选择。
        </p>
        <div
          v-if="selected"
          :key="fileKey"
          class="files"
        >
          <label>
            工作簿（.xlsx）
            <input
              type="file"
              accept=".xlsx"
              aria-label="导入工作簿"
              :disabled="locked || !ready"
              @change="pickWorkbook"
            >
            <span
              v-if="criticality && workbook"
              class="workbook-name"
            >{{ workbook.name }}</span>
            <span
              v-if="fieldError('sourceFileId')"
              class="tool-error"
            >{{ fieldError('sourceFileId') }}</span>
          </label>
          <template v-if="selected.attachmentCategories?.length">
            <el-select
              v-model="category"
              aria-label="附件分类"
              :disabled="locked"
            >
              <el-option
                v-for="item in selected.attachmentCategories"
                :key="item"
                :value="item"
                :label="item"
              />
            </el-select>
            <label>
              行附件
              <input
                type="file"
                multiple
                aria-label="导入行附件"
                :disabled="locked"
                @change="pickAttachments"
              >
              <span
                v-if="fieldError('attachments')"
                class="tool-error"
              >{{ fieldError('attachments') }}</span>
            </label>
          </template>
          <el-button
            :type="job ? 'default' : 'primary'"
            :disabled="!ready || !workbook || locked"
            :loading="active === 'validate'"
            @click="validate"
          >
            预校验
          </el-button>
        </div>
        <p
          v-else
          class="instruction"
        >
          请先选择导入定义，再下载对应的 Excel 模板。
        </p>
      </section>
      <p
        v-if="reviewNote"
        role="status"
      >
        {{ reviewNote }}
      </p>
      <p
        v-if="error"
        class="tool-error"
        role="alert"
      >
        {{ error }}
      </p>
      <div
        v-if="readbackId"
        class="tool-heading"
        role="status"
      >
        <span v-if="active === 'confirm'">正在确认写入，请勿重复操作…</span>
        <span v-else-if="active === 'refresh'">正在读取任务…</span>
        <template v-else>
          <span>最新结果尚未核实，请先刷新原任务，不要重复导入。</span>
          <el-button
            :disabled="busy"
            @click="update('refresh')"
          >
            刷新任务
          </el-button>
        </template>
      </div>
      <p v-if="importReceiptId(readbackId || job?.id)">
        <router-link :to="{ name: 'import-receipt', params: { id: readbackId || job?.id } }">
          打开只读回执链接
        </router-link>
      </p>
      <p
        v-if="job?.id && job.status === 'VALIDATED' && job.availableActions?.some(a => a.code === 'submit-review')
          && [equipmentDefinition, 'T10_PIPELINE'].includes(code)"
      >
        <router-link :to="{ name: 'imports', query: { definition: code, resume: job.id } }">
          保留本任务链接，审批后由本人回到向导核对原件
        </router-link>
      </p>
      <el-button
        v-if="job && !workbook"
        :disabled="busy"
        @click="reset"
      >
        返回准备工作簿
      </el-button>
      <ImportReport
        v-if="job"
        :job="job"
        :disabled="busy"
        :file-name="workbook?.name ?? ''"
        :scope="workbook ? scope : '本人原任务 ' + job.id"
        @submit-review="update('submit-review')"
        @confirm="update('confirm')"
        @refresh="update('refresh')"
        @errors="errors"
        @result="result"
      />
    </template>
  </section>
</template>

<style scoped>
.tool-page { grid-template-columns: minmax(0, 1fr); }
.setup { display: grid; gap: 16px; padding: 18px; min-width: 0; }
h2, p { margin: 0; }
h2 { font-size: 16px; }
.settings { display: grid; gap: 16px; grid-template-columns: minmax(0, 1.3fr) repeat(3, minmax(0, 1fr)); }
.settings .el-form-item { min-width: 0; margin-bottom: 0; }
.settings :deep(.el-form-item__label) { color: var(--c-text-2); }
.instruction { color: var(--c-text-2); line-height: 1.6; font-size: 13px; }
.files { display: flex; flex-wrap: wrap; gap: 14px 32px; padding-top: 14px; border-top: 1px solid var(--c-line); align-items: flex-end; }
.files label { display: grid; grid-template-columns: minmax(0, 1fr); min-width: 0; gap: 6px; max-width: 100%; color: var(--c-text-2); }
.workbook-name { max-width: min(100%, 48ch); overflow-wrap: anywhere; }
.files input { font-size: 13px; max-width: 100%; min-width: 0; }
.files input::file-selector-button { height: 32px; margin-right: 8px; padding-inline: 12px; border-radius: 3px; border: 1px solid var(--c-line-strong); background: var(--c-surface-2); color: inherit; cursor: pointer; }
.files .el-select { width: min(100%, 180px); }
.files .el-button { margin-left: auto; }
@media (max-width: 980px) { .settings { grid-template-columns: repeat(2, minmax(0, 1fr)); } }
@media (max-width: 600px) { .settings { grid-template-columns: minmax(0, 1fr); } }
</style>
