<script setup lang="ts">
import { computed, nextTick, ref, watch } from "vue";
import type { ImportJob } from "@/api/imports";
import { criticalityDefinition, equipmentDefinition } from "../use-import-job";
import ImportRows from "./ImportRows.vue";

const props = defineProps<{
  job: ImportJob;
  disabled: boolean;
  fileName: string;
  scope: string;
  readOnly?: boolean;
}>();
const emit = defineEmits<{ submitReview: []; confirm: []; refresh: []; errors: []; result: [] }>();
const checking = ref(false);
const review = ref<HTMLElement>();
const equipment = computed(() => props.job.defCode === equipmentDefinition || props.job.defCode === "T10_PIPELINE");
const bom = computed(() => props.job.defCode === "T13_BOM");
const criticality = computed(() => props.job.defCode === criticalityDefinition);
const offered = computed(() => !props.readOnly && props.job.availableActions?.some((item) => item.code === "confirm"));
// 旧定义可能未提供逐行计划，不能把默认 0 当成“整批无变动”。
const hasPlan = computed(() => equipment.value || bom.value || criticality.value || [props.job.predictedCreated, props.job.predictedUpdated,
  props.job.predictedReplayed].some((value) => (value ?? 0) > 0));
const blocked = computed(() => {
  const job = props.job;
  if (!job.id || !Number.isInteger(job.version) || !job.totalRows || job.errorRows !== 0 || job.rowIssues?.length) return true;
  if (!hasPlan.value) return false;
  const values = [job.predictedCreated, job.predictedUpdated, job.predictedReplayed];
  return values.some((value) => value === undefined || !Number.isInteger(value) || value < 0)
    || values.reduce<number>((sum, value) => sum + (value ?? 0), 0) !== job.totalRows;
});
const preflight = computed(() => props.job.status === "VALIDATED");
const stats = computed(() => {
  const job = props.job;
  const counters = [{ title: "工作簿总行数", value: job.totalRows }];
  if (preflight.value) {
    counters.push({ title: "错误行", value: job.errorRows });
    if (hasPlan.value) counters.push(
      { title: "预计新增", value: job.predictedCreated },
      { title: "预计更新", value: job.predictedUpdated },
      { title: "预计原样回读", value: job.predictedReplayed },
    );
  } else {
    counters.push({ title: "已新增", value: job.createdRows }, { title: "已更新", value: job.updatedRows });
    if (hasPlan.value) counters.push({ title: "原样回读", value: job.replayedRows });
    counters.push({ title: "失败或未提交", value: job.failedRows });
  }
  return counters;
});
watch(() => props.job, () => { checking.value = false; });
async function inspect(): Promise<void> {
  if (props.disabled || !offered.value || blocked.value) return;
  checking.value = true;
  await nextTick();
  review.value?.focus();
}
function apply(): void {
  if (!checking.value || props.disabled || !offered.value || blocked.value) return;
  checking.value = false;
  emit("confirm");
}
</script>

<template>
  <section
    class="panel report"
    aria-label="导入任务详情"
  >
    <div class="tool-heading">
      <h2>
        {{ preflight ? '2 · 预校验' : '3 · 导入结果' }}
        <span role="status">{{ job.statusName }}</span>
      </h2>
      <div class="tool-toolbar">
        <el-button
          :disabled="disabled"
          @click="emit('refresh')"
        >
          刷新任务
        </el-button>
        <el-button
          v-if="job.errorFileId"
          :disabled="disabled"
          @click="emit('errors')"
        >
          下载错误行
        </el-button>
        <el-button
          v-if="job.resultFileId"
          :disabled="disabled"
          @click="emit('result')"
        >
          下载结果
        </el-button>
        <el-button
          v-if="!readOnly && !checking && job.availableActions?.some((a) => a.code === 'submit-review')"
          :disabled="disabled || blocked"
          @click="emit('submitReview')"
        >
          提交设备组核对
        </el-button>
        <el-button
          v-if="offered && !checking"
          type="primary"
          :disabled="disabled || blocked"
          @click="inspect"
        >
          确认导入
        </el-button>
      </div>
    </div>
    <dl class="tool-summary">
      <div
        v-for="counter in stats"
        :key="counter.title"
      >
        <dt>{{ counter.title }}</dt>
        <dd>{{ counter.value ?? '—' }}</dd>
      </div>
    </dl>
    <p
      v-if="job.status === 'FAILED'"
      role="alert"
      class="tool-error"
    >
      导入中断。已提交的批次保留，系统不会自动重试。
      <template v-if="!criticality">
        请先核对回执和台账，修正后重新预校验。
      </template>
    </p>
    <p
      v-else-if="preflight && job.errorRows"
      role="alert"
      class="tool-error"
    >
      整份工作簿暂不能导入，尚未写入。请核对错误行后重新选择文件。
    </p>
    <p
      v-else-if="offered && blocked"
      role="alert"
      class="tool-error"
    >
      {{ job.totalRows === 0 ? '工作簿没有数据行，请填写后重新预校验。' : '预校验明细或版本不完整，请刷新任务后再核对。' }}
    </p>
    <p v-else-if="preflight && readOnly">
      这是本次服务器预校验的只读回执，尚无已完成导入结果。
    </p>
    <p
      v-else-if="preflight && !offered"
      role="status"
    >
      服务端未提供确认操作，请刷新任务或检查当前授权。
    </p>
    <p
      v-else-if="job.status === 'IMPORTING'"
      role="status"
    >
      服务器正在分批处理，请稍后刷新任务，不要重复导入。
    </p>
    <p v-else-if="equipment && preflight">
      预校验尚未写入。原样回读只返回历史回执，不新增或更新设备。
    </p>
    <p v-else-if="equipment && job.resultFileId">
      请下载结果保存设备编码、位号和版本。原样回读的记录不是本次写入。
    </p>
    <template v-if="criticality">
      <p v-if="preflight && !job.errorRows">
        预览只列原表输入。请核对位号、五项分数、评估人工号和日期。等级由服务器计算，确认成功才生效。
      </p>
      <p v-if="job.status === 'FAILED'">
        先核对回执、设备档案和评估历史。核实当前版本、安装和评估人后，修正未提交行并重新预校验、确认。
      </p>
      <p v-if="job.resultFileId">
        下载结果，按设备编码、位号和评估日期核对等级、加权得分、定级依据及写后版本。
      </p>
      <p v-if="job.status === 'DONE' && !job.resultFileId">
        当前未提供结果文件，请刷新任务或核对查看权限，再查设备档案和评估历史。
      </p>
      <p v-if="preflight ? job.predictedReplayed : job.replayedRows">
        原样回读沿用原成功回执，不重复追加评估，也不重新定级。
      </p>
    </template>
    <div
      v-if="checking && offered && !blocked"
      ref="review"
      class="review"
      role="group"
      aria-label="确认写入范围"
      tabindex="-1"
    >
      <strong>请核对本次写入范围</strong>
      <p>{{ fileName }} · {{ scope }} · 共 {{ job.totalRows }} 行</p>
      <p v-if="hasPlan">
        预计新增 {{ job.predictedCreated }} 行、更新 {{ job.predictedUpdated }} 行、原样回读 {{ job.predictedReplayed }} 行。
      </p>
      <p v-if="job.defCode === 'T10_PIPELINE'">
        本次将按已核准的原件建立管线位置和设备档案。请核对装置、单元、位置编码及管线号。
      </p>
      <p v-if="bom">
        请核对设备或型号归属、原安装与明细版本。新增和更新分别办理，数量空白保留原值，存货编码不表示库存。
      </p>
      <p v-if="equipment">
        确认时会重新检查设备版本和安装关系；换装或调拨冲突不会覆盖现役设备。
      </p>
      <p v-if="criticality">
        确认时重新核对实物与安装、版本、评估人、最新评估、分类策略、模型和授权。新增评估将同步当前等级和设备版本，保留原历史。
      </p>
      <p>按批次提交。如果中途失败，已提交批次不会撤回。</p>
      <div class="tool-toolbar">
        <el-button
          type="primary"
          :disabled="disabled"
          @click="apply"
        >
          确认写入
        </el-button>
        <el-button
          :disabled="disabled"
          @click="checking = false"
        >
          返回核对
        </el-button>
      </div>
    </div>
    <p
      v-if="equipment && job.rowIssues?.length"
      class="page-note"
    >
      以工作表和行号查找原记录。刷新任务可重新核对当前可见的差异。换装、调拨请走设备变动申请，不能用旧表覆盖。
    </p>
    <ImportRows :job="job" />
  </section>
</template>

<style scoped>
.report { display: grid; grid-template-columns: minmax(0, 1fr); min-width: 0; gap: 14px; padding: 18px; }
h2, p { margin: 0; }
h2 { font-size: 16px; }
h2 span { margin-left: 12px; font-size: 14px; font-weight: normal; }
p { line-height: 1.6; overflow-wrap: anywhere; }
.tool-summary { padding-block: 12px; gap: 16px 36px; }
.tool-summary dd { font-size: 18px; text-align: right; }
.tool-summary dt { font-size: 13px; margin-bottom: 4px; }
.review { min-width: 0; grid-template-columns: minmax(0, 1fr); padding: 14px 16px; display: grid; gap: 8px; background: var(--c-ink-bg); border: 1px solid var(--c-ink); }
.review:focus { outline: 2px solid var(--c-ink); outline-offset: 2px; }
.tool-toolbar .el-button + .el-button { margin-left: 0; }
</style>
