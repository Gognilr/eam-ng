<script setup lang="ts">
import { computed } from "vue";
import type { ImportJob } from "@/api/imports";
import { equipmentDefinition } from "../use-import-job";

const props = defineProps<{ job: ImportJob }>();
const names = new Map([
  ["tagNo", "核对位号"], ["equipCode", "设备编码"], ["version", "设备版本"], ["name", "设备名称"],
  ["manufacturerName", "制造商"], ["modelName", "型号编号"], ["serialNo", "出厂编号"],
  ["manufactureDate", "出厂日期"], ["commissionDate", "投用日期"], ["useStatus", "使用状态"],
  ["techStatus", "技术状况"], ["specialEquipment", "特种设备"], ["seKindCode", "特种设备种类"],
  ["seCatalogCode", "特种设备品种"], ["assetCategoryCode", "资产分类"],
  ["finAssetNo", "财务资产编号"], ["remark", "备注"],
]);
const equipment = computed(() => props.job.defCode === equipmentDefinition);
const issues = computed(() => props.job.rowIssues?.map((issue) => ({
  ...issue, source: equipment.value ? original(issue.sheetName, issue.rowNumber) : [],
})));
function original(sheet?: string, number?: number) {
  if (!sheet || number == null) return [];
  const values = props.job.preview?.find((row) => row.sheetName === sheet && row.rowNumber === number)?.values;
  if (!values) return [];
  return ([["tagNo", "位号"], ["equipCode", "编码"], ["version", "版本"]] as const)
    .flatMap(([key, label]) => {
      const value = values[key];
      return value == null || value === "" ? [] : [label + " " + String(value)];
    });
}
const columns = computed(() => {
  const keys = new Set(props.job.preview?.flatMap((row) => Object.keys(row.values ?? {})));
  if (!equipment.value) return [...keys].filter((key) => !key.startsWith("template_"));
  // JSON 对象键的顺序不等于模板表头顺序。先排出位号、永久编码和版本，再放动态参数。
  return [...names.keys()].filter((key) => keys.has(key)).concat(
    [...keys].filter((key) => !names.has(key) && !key.startsWith("template_")),
  );
});
function heading(key?: string) {
  if (!key) return "整行";
  if (key.startsWith("template_")) return "模板版本";
  if (!equipment.value) return key;
  return names.get(key) ?? (key.startsWith("attr.") ? "参数 · " + key.slice("attr.".length) : key);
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
      <table>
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
      <template v-if="equipment">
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
              :class="{ number: column === 'version' }"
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
              :class="{ number: column === 'version' }"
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
</style>
