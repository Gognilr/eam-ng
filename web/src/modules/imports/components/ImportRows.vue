<script setup lang="ts">
import { computed } from "vue";
import type { ImportJob } from "@/api/imports";
import { criticalityDefinition, equipmentDefinition } from "../use-import-job";

const props = defineProps<{ job: ImportJob }>();
const equipmentNames = new Map([
  ["tagNo", "核对位号"], ["equipCode", "设备编码"], ["version", "设备版本"], ["name", "设备名称"],
  ["manufacturerName", "制造商"], ["modelName", "型号编号"], ["serialNo", "出厂编号"],
  ["manufactureDate", "出厂日期"], ["commissionDate", "投用日期"], ["useStatus", "使用状态"],
  ["techStatus", "技术状况"], ["specialEquipment", "特种设备"], ["seKindCode", "特种设备种类"],
  ["seCatalogCode", "特种设备品种"], ["assetCategoryCode", "资产分类"],
  ["finAssetNo", "财务资产编号"], ["remark", "备注"],
]);
const pipelineNames = new Map<string, string>([
  ["unitCode", "装置编码"], ["areaCode", "单元编码"], ["positionCode", "拟建位置编码"], ...equipmentNames,
  ["tagNo", "管线号"], ["attr.startPoint", "起点"], ["attr.endPoint", "终点"], ["attr.medium", "介质"],
  ["attr.nominalDiameter", "公称直径"], ["attr.pipeGrade", "管道级别"], ["attr.material", "材质"],
  ["attr.designPressure", "设计压力"], ["attr.designTemperature", "设计温度"],
  ["attr.operatingPressure", "操作压力"], ["attr.operatingTemperature", "操作温度"],
  ["attr.insulation", "保温类型"], ["attr.length", "长度"], ["attr.corrosionFocus", "腐蚀监测重点"],
]);
const bomNames = new Map([
  ["tagNo", "原位号"], ["equipCode", "永久设备编码"], ["manufacturerName", "制造商"], ["modelNo", "型号编号"],
  ["parentVersion", "归属版本"], ["partName", "部件名称"], ["intent", "操作"], ["lineVersion", "明细版本"],
  ["u8Code", "存货编码"], ["qty", "用量"], ["unit", "单位"], ["keySpare", "关键备件"], ["minimum", "最低储备量"],
]);
const assessmentNames = new Map([
  ["tagNo", "核对位号"], ["equipCode", "永久设备编码"], ["equipmentVersion", "设备版本"],
  ["sScore", "安全影响 S"], ["eScore", "环保影响 E"], ["pScore", "生产影响 P"],
  ["mScore", "维修难度与成本 M"], ["fScore", "故障频率 F"],
  ["assessorEmpNo", "评估人工号"], ["assessmentDate", "评估日期"],
]);
const criticality = computed(() => props.job.defCode === criticalityDefinition);
const equipment = computed(() => props.job.defCode === equipmentDefinition);
const names = computed(() => criticality.value ? assessmentNames : equipment.value ? equipmentNames
  : props.job.defCode === "T10_PIPELINE" ? pipelineNames : props.job.defCode === "T13_BOM" ? bomNames : undefined);
const issues = computed(() => props.job.rowIssues?.map((issue) => ({
  ...issue, source: names.value ? original(issue.sheetName, issue.rowNumber) : [],
})));
function original(sheet?: string, number?: number) {
  if (!sheet || number == null) return [];
  const values = props.job.preview?.find((row) => row.sheetName === sheet && row.rowNumber === number)?.values;
  if (!values) return [];
  if (props.job.defCode === "T13_BOM") {
    return ["tagNo", "equipCode", "modelNo", "partName", "parentVersion", "lineVersion"]
      .flatMap(key => values[key] == null ? [] : [bomNames.get(key) + " " + String(values[key])]);
  }
  return ([["tagNo", "位号"], ["equipCode", "编码"], [criticality.value ? "equipmentVersion" : "version", "版本"]] as const)
    .flatMap(([key, label]) => {
      const value = values[key];
      return value == null || value === "" ? [] : [label + " " + String(value)];
    });
}
const columns = computed(() => {
  const keys = new Set(props.job.preview?.flatMap((row) => Object.keys(row.values ?? {})));
  const labels = names.value;
  if (!labels) return [...keys].filter((key) => !key.startsWith("template_"));
  // JSON 对象键的顺序不等于模板表头顺序。先排出位号、永久编码和版本，再放动态参数。
  return [...labels.keys()].filter((key) => keys.has(key)).concat(
    [...keys].filter((key) => !labels.has(key) && !key.startsWith("template_")),
  );
});
function heading(key?: string) {
  if (!key) return "整行";
  if (key.startsWith("template_")) return "模板版本";
  if (!names.value) return key;
  return names.value.get(key) ?? (key.startsWith("attr.") ? "参数 · " + key.slice("attr.".length) : key);
}
function numeric(key: string) {
  return key === "version" || (criticality.value && (key === "equipmentVersion" || key.endsWith("Score")));
}
function display(key: string, value: unknown) {
  if (value == null || value === "") return "—";
  if (key === "mobile" || key === "idCard") return "已隐藏";
  if (typeof value === "boolean") return value ? "是" : "否";
  return String(value);
}
</script>

<template>
  <section v-if="job.rowIssues?.length">
    <h3>
      问题明细
      <span>展示前 {{ job.rowIssues.length }} 处问题，行号对应原工作簿</span>
    </h3>
    <div
      class="table-wrap"
      role="region"
      aria-label="导入问题明细"
      tabindex="0"
    >
      <table :class="{ assessment: criticality }">
        <thead>
          <tr>
            <th scope="col">
              工作表
            </th>
            <th
              scope="col"
              class="number"
            >
              行号
            </th>
            <th scope="col">
              字段
            </th>
            <th scope="col">
              {{ equipment ? '差异与处理办法' : '原因' }}
            </th>
          </tr>
        </thead>
        <tbody>
          <tr
            v-for="(issue, index) in issues"
            :key="index"
          >
            <td>{{ issue.sheetName || '—' }}</td>
            <td class="number font-mono">
              {{ issue.rowNumber ?? '—' }}
            </td>
            <td>
              {{ heading(issue.columnKey) }}
              <div
                v-if="issue.source.length"
                class="source"
              >
                原表
                <span
                  v-for="part in issue.source"
                  :key="part"
                  class="font-mono"
                >{{ part }}</span>
              </div>
            </td>
            <td class="tool-error reason">
              {{ issue.message }}
            </td>
          </tr>
        </tbody>
      </table>
    </div>
    <p
      v-if="job.errorFileId"
      class="page-note"
    >
      <template v-if="criticality">
        按工作表、行号和字段核对错误行。请核实当前实物、安装和评估历史后，用对应模板重新预校验。
      </template>
      <template v-else-if="equipment">
        错误工作簿保留原表和处理提示，不含实时差异。请先核对台账和安装履历，资料维护用最新模板重新预校验。
      </template>
      <template v-else>
        全部原因见系统生成的错误工作簿。修正后可直接重新预校验，无需删除「错误原因」列。若原表已有 512 个业务列，请用原模板重新预校验。
      </template>
    </p>
  </section>
  <section v-if="job.preview?.length">
    <h3>
      工作簿预览
      <span>前 {{ job.preview.length }} 行 / 共 {{ job.totalRows ?? '—' }} 行 · 仅显示输入内容，不代表已写入</span>
    </h3>
    <div
      class="table-wrap"
      role="region"
      aria-label="工作簿预览"
      tabindex="0"
    >
      <table class="preview">
        <thead>
          <tr>
            <th scope="col">
              工作表
            </th>
            <th
              scope="col"
              class="number"
            >
              行号
            </th>
            <th
              v-for="column in columns"
              :key="column"
              scope="col"
              :class="{ number: numeric(column) }"
            >
              {{ heading(column) }}
            </th>
          </tr>
        </thead>
        <tbody>
          <tr
            v-for="(row, index) in job.preview"
            :key="index"
          >
            <td>{{ row.sheetName }}</td>
            <td class="number font-mono">
              {{ row.rowNumber }}
            </td>
            <td
              v-for="column in columns"
              :key="column"
              class="font-mono"
              :class="{ number: numeric(column) }"
            >
              {{ display(column, row.values?.[column]) }}
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </section>
</template>

<style scoped>
section { min-width: 0; }
h3 { margin: 0 0 10px; font-size: 15px; }
h3 span { margin-inline-start: 8px; color: var(--c-text-2); font-size: 13px; font-weight: 400; }
.table-wrap { overflow: auto; max-height: 320px; border: 1px solid var(--c-line); }
table { border-collapse: separate; border-spacing: 0; text-align: left; font-size: 13px; width: 100%; }
th, td { height: 41px; padding: 8px 12px; border-bottom: 1px solid var(--c-line); overflow-wrap: anywhere; }
th { position: sticky; top: 0; background: var(--c-surface-2); color: var(--c-text-2); white-space: nowrap; }
tr:last-child td { border-bottom: 0; }
tr:hover td { background: var(--c-surface-2); }
.number { text-align: right; width: 76px; }
.reason { width: 55%; min-width: 240px; line-height: 1.6; }
.source { display: flex; flex-wrap: wrap; gap: 2px 10px; min-width: 162px; margin-top: 4px; color: var(--c-text-2); }
.preview td:not(.number) { min-width: 120px; max-width: 380px; }
@media (max-width: 600px) {
  .assessment { table-layout: fixed; }
  .assessment :is(th, td) { padding-inline: 6px; }
  .assessment th:first-child { width: 23%; }
  .assessment .number { width: 16%; }
  .assessment th:nth-child(3) { width: 26%; }
  .assessment :is(.reason, .source) { min-width: 0; width: auto; }
}
</style>
