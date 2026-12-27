import { hashKey } from "@tanstack/vue-query";
import type { components } from "@/api/generated/schema";
import { formatDateTime } from "@/utils/date-time";
import { isAssetId } from "./use-ledger-filters";

type Schema = components["schemas"];
export type Field = Schema["LedgerField"];
type LedgerPage = Schema["EquipmentLedgerPage"];
type Search = Schema["EquipmentLedgerSearch"];
type Filter = { field: string; op: string; values: string[] };
export type Selection = {
  versionId: string;
  fields: Field[];
  filters: Filter[];
  columns: string[];
  sort: { field: string; direction: "asc" | "desc" }[];
};

export const operators = new Map([
  ["eq", "等于"], ["ne", "不等于"], ["gt", "大于"], ["gte", "大于等于"], ["lt", "小于"], ["lte", "小于等于"],
  ["between", "介于（含两端）"], ["before", "早于"], ["after", "晚于"], ["in", "属于任一项"],
  ["not_in", "不属于任一项"], ["contains", "包含"], ["starts_with", "开头是"], ["is_true", "是"], ["is_false", "否"],
]);

export const multiple = (op: string) => op === "in" || op === "not_in";
export const numeric = (f?: Field) => f?.dataType === "NUMBER" || f?.dataType === "INTEGER";
export const heading = (f: Field) => {
  const suffix = f.dataType === "DATETIME" ? "北京时间" : f.dataType === "DICT" ? "字典编码" : f.unitCode;
  return f.label + (suffix ? " / " + suffix : "");
};
export const cellKey = (f: Field) => "parameter:" + f.fieldPath;
const decimal = /^-?(?:0|[1-9]\d*)(?:\.\d+)?$/;
const integer = /^-?(?:0|[1-9]\d*)$/;
const scalarTypes = new Set(["TEXT", "TEXTAREA", "ENUM", "DICT", "NUMBER", "INTEGER", "DATE", "DATETIME", "BOOLEAN"]);

function validValue(f: Field, value: string) {
  if (typeof value !== "string" || !value) return false;
  if (numeric(f)) return (f.dataType === "INTEGER" ? integer : decimal).test(value);
  if (f.dataType === "BOOLEAN") return value === "true" || value === "false";
  if (f.dataType === "ENUM") return Object.hasOwn(f.options, value);
  return true;
}

function comparison(filter: Filter, fields: Field[]): Schema["LedgerComparison"] {
  const f = fields.find((field) => field.fieldPath === filter.field && field.searchable);
  const { op, values } = filter;
  if (!f || !f.operators.includes(op) || !operators.has(op)) throw new Error("请选择筛选参数和比较方式。");
  const leaf = { fact: "equipment.attr." + f.fieldPath, op };
  if (op === "is_true" || op === "is_false") return leaf;
  const inputs = op === "between" ? [values[0], values[1]] : multiple(op) ? values : [values[0]];
  const checked = inputs.map((input) => {
    const value = input ?? "";
    if (!value.trim()) throw new Error("请填写" + f.label + "的条件值。");
    if (!validValue(f, value)) {
      const hint = numeric(f) ? (f.dataType === "INTEGER" ? "请输入整数" : "请输入十进制数") : "请重新选择";
      throw new Error(f.label + "的条件值无效，" + hint + "。");
    }
    // W02 时间控件明确标注北京时间，提交保留输入的小数秒。
    return f.dataType === "DATETIME" ? value + "+08:00" : value;
  });
  if (!checked.length) throw new Error("请选择" + f.label + "的条件值。");
  return { ...leaf, value: op === "between" || multiple(op) ? checked : checked[0] };
}

// Q-688。三个选择互相独立，排序与展示共用 listable 白名单。
export function parameterRequest(selection?: Selection): Partial<Search> {
  if (!selection) return {};
  const { versionId, fields, filters, columns, sort } = selection;
  const allowed = new Set(fields.filter((f) => f.listable).map((f) => f.fieldPath));
  if (columns.some((k) => !allowed.has(k)) || new Set(columns).size !== columns.length)
    throw new Error("请重新选择参数列。");
  if (sort.some((s) => !allowed.has(s.field) || !["asc", "desc"].includes(s.direction))
    || new Set(sort.map((s) => s.field)).size !== sort.length)
    throw new Error("请选择排序参数，同一个参数只能排序一次。");
  const body: Partial<Search> = { versionId };
  if (filters.length) body.condition = { all: filters.map((filter) => comparison(filter, fields)) };
  if (columns.length) body.columns = columns;
  if (sort.length) body.sort = sort.map((s) => s.field + "," + s.direction);
  return body;
}

function validField(f: Field) {
  return f && typeof f.fieldPath === "string" && /^[a-z][A-Za-z0-9]*(?:\.[A-Za-z][A-Za-z0-9_]*)?$/.test(f.fieldPath)
    && scalarTypes.has(f.dataType) && (!f.fieldPath.includes(".") || numeric(f))
    && typeof f.label === "string" && f.label.trim() && (f.unitCode == null || typeof f.unitCode === "string")
    && typeof f.searchable === "boolean" && typeof f.listable === "boolean" && (f.listable || f.searchable)
    && Array.isArray(f.operators) && f.operators.every((op) => operators.has(op))
    && f.options && typeof f.options === "object" && !Array.isArray(f.options)
    && Object.values(f.options).every((label) => typeof label === "string");
}

function display(f: Field, values: Record<string, string>) {
  if (!Object.hasOwn(values, f.fieldPath)) return "未填写或不适用";
  const text = values[f.fieldPath]!;
  switch (f.dataType) {
    case "BOOLEAN": return text === "true" ? "是" : "否";
    case "ENUM": return f.options[text];
    case "DATETIME": return formatDateTime(text);
    default: return text;
  }
}

export function checkedPage(data: LedgerPage, body: Search, selection?: Selection) {
  const mismatch = new Error("无法核对台账参数和实物，请重新读取。");
  if (!data || data.page !== body.page || data.size !== body.size || !Array.isArray(data.items)
    || !Number.isSafeInteger(data.total) || data.total < data.items.length || data.items.length > body.size
    || !Array.isArray(data.fields) || !data.fields.every(validField)
    || new Set(data.fields.map((f) => f.fieldPath)).size !== data.fields.length
    || (data.versionId == null ? data.fields.length : !isAssetId(data.versionId))
    || (selection && (data.versionId !== selection.versionId || hashKey(data.fields) !== hashKey(selection.fields))))
    throw mismatch;
  const columns = (body.columns ?? []).map((key) => {
    const field = data.fields.find((f) => f.fieldPath === key && f.listable);
    if (!field) throw mismatch;
    return field;
  });
  const seen = new Set<string>();
  const items = data.items.map((row) => {
    const e = row?.equipment;
    const values = row?.values;
    if (!isAssetId(e?.id) || seen.has(e.id.toLowerCase()) || typeof e.equipCode !== "string" || !e.equipCode.trim() || e.installationId != null
      || e.installedAt != null || e.removedAt != null || ((body.locationId || e.locationId != null) && !isAssetId(e.locationId))
      || !values || typeof values !== "object" || Array.isArray(values)
      || Object.entries(values).some(([path, value]) => !columns.some((f) => f.fieldPath === path && validValue(f, value))))
      throw mismatch;
    seen.add(e.id.toLowerCase());
    return { ...e, ...Object.fromEntries(columns.map((f) => [cellKey(f), display(f, values)])) };
  });
  const settings: Selection | undefined = selection ?? (data.versionId ? {
    versionId: data.versionId, fields: data.fields, filters: [], columns: [], sort: [],
  } : undefined);
  return { kind: "equipment" as const, items, total: data.total, page: data.page, size: data.size, settings, columns };
}
