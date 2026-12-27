<script setup lang="ts">
import { computed, ref } from "vue";
import { heading, multiple, numeric, operators, parameterRequest, type Selection } from "../ledger-parameters";

const props = defineProps<{ settings: Selection; confirming: boolean }>();
const emit = defineEmits<{ submit: [selection: Selection] }>();
const searchable = props.settings.fields.filter((f) => f.searchable && f.operators.length);
const listable = props.settings.fields.filter((f) => f.listable);
const field = (path: string) => searchable.find((f) => f.fieldPath === path);
const draft = ref<Selection>({
  ...props.settings,
  filters: props.settings.filters.map((item) => ({ ...item, values: [...item.values] })),
  columns: [...props.settings.columns],
  sort: props.settings.sort.map((item) => ({ ...item })),
});
function choices({ filters, columns, sort }: Selection) {
  return JSON.stringify({ filters, columns, sort });
}
const dirty = computed(() => choices(draft.value) !== choices(props.settings));
const error = ref("");
function selectField(index: number) {
  const filter = draft.value.filters[index]!;
  filter.op = field(filter.field)?.operators[0] ?? "";
  filter.values = [""];
}
function clear() {
  draft.value.filters = [];
  draft.value.columns = [];
  draft.value.sort = [];
  error.value = "";
}
function submit() {
  try {
    parameterRequest(draft.value);
    error.value = "";
    emit("submit", draft.value);
  } catch (reason) {
    error.value = reason instanceof Error ? reason.message : "请核对参数条件。";
  }
}
</script>

<template>
  <form
    class="parameters"
    aria-label="台账参数"
    autocomplete="off"
    @submit.prevent="submit"
  >
    <div class="tools">
      <strong>参数筛选</strong>
      <button
        v-if="searchable.length"
        type="button"
        @click="draft.filters.push({ field: '', op: '', values: [''] })"
      >
        添加条件
      </button>
      <button
        v-if="listable.length"
        type="button"
        :disabled="draft.sort.length >= listable.length"
        @click="draft.sort.push({ field: '', direction: 'asc' })"
      >
        添加排序
      </button>
      <span>各版按原值查询，单位不同不换算。{{ draft.filters.length > 1 ? '所有条件须同时满足。' : '' }}</span>
    </div>
    <div
      v-for="(item, index) in draft.filters"
      :key="index"
      class="line"
    >
      <select
        v-model="item.field"
        :aria-label="'筛选参数 ' + (index + 1)"
        @change="selectField(index)"
      >
        <option value="">
          选择筛选参数
        </option>
        <option
          v-for="f in searchable"
          :key="f.fieldPath"
          :value="f.fieldPath"
        >
          {{ heading(f) }}
        </option>
      </select>
      <select
        v-if="item.field"
        v-model="item.op"
        :aria-label="'比较方式 ' + (index + 1)"
        @change="item.values = ['', ...(item.op === 'between' ? [''] : [])]"
      >
        <option
          v-for="op in field(item.field)?.operators"
          :key="op"
          :value="op"
        >
          {{ operators.get(op) }}
        </option>
      </select>
      <div
        v-if="item.field && !['is_true', 'is_false'].includes(item.op)"
        class="inputs"
      >
        <span v-if="field(item.field)?.dataType === 'DATETIME'">北京时间</span>
        <template
          v-for="(_, n) in item.values"
          :key="n"
        >
          <span v-if="n && item.op === 'between'">至</span>
          <select
            v-if="field(item.field)?.dataType === 'ENUM'"
            v-model="item.values[n]"
            :aria-label="'条件值 ' + (index + 1) + (n ? ' 第' + (n + 1) + '项' : '')"
          >
            <option value="">
              请选择
            </option>
            <option
              v-for="(label, code) in field(item.field)?.options"
              :key="code"
              :value="code"
            >
              {{ label }}
            </option>
          </select>
          <input
            v-else
            v-model="item.values[n]"
            :type="field(item.field)?.dataType === 'DATE' ? 'date' : field(item.field)?.dataType === 'DATETIME' ? 'datetime-local' : 'text'"
            :inputmode="numeric(field(item.field)) ? 'decimal' : undefined"
            :step="field(item.field)?.dataType === 'DATETIME' ? 'any' : undefined"
            :placeholder="field(item.field)?.dataType === 'DICT' ? '字典编码' : item.op === 'between' ? (n ? '上限' : '下限') : '条件值'"
            :aria-label="(n && item.op === 'between' ? '上限 ' : '条件值 ') + (index + 1) + (n && multiple(item.op) ? ' 第' + (n + 1) + '项' : '')"
          >
        </template>
        <template v-if="multiple(item.op)">
          <button
            type="button"
            @click="item.values.push('')"
          >
            加一项
          </button>
          <button
            v-if="item.values.length > 1"
            type="button"
            @click="item.values.pop()"
          >
            减一项
          </button>
        </template>
      </div>
      <button
        type="button"
        :aria-label="'删除条件 ' + (index + 1)"
        @click="draft.filters.splice(index, 1)"
      >
        删除条件
      </button>
    </div>
    <div
      v-for="(item, index) in draft.sort"
      :key="index"
      class="line"
    >
      <select
        v-model="item.field"
        :aria-label="'排序参数 ' + (index + 1)"
      >
        <option value="">
          选择排序参数
        </option>
        <option
          v-for="f in listable"
          :key="f.fieldPath"
          :value="f.fieldPath"
          :disabled="draft.sort.some((s, n) => n !== index && s.field === f.fieldPath)"
        >
          {{ heading(f) }}
        </option>
      </select>
      <select
        v-model="item.direction"
        :aria-label="'排序方向 ' + (index + 1)"
      >
        <option value="asc">
          升序
        </option>
        <option value="desc">
          降序
        </option>
      </select>
      <span>第 {{ index + 1 }} 顺位，缺值排后</span>
      <button
        type="button"
        :aria-label="'删除排序 ' + (index + 1)"
        @click="draft.sort.splice(index, 1)"
      >
        删除排序
      </button>
    </div>
    <div
      v-if="listable.length"
      class="columns"
      role="group"
      aria-label="显示参数列"
    >
      <strong>显示列</strong>
      <label
        v-for="f in listable"
        :key="f.fieldPath"
      >
        <input
          v-model="draft.columns"
          type="checkbox"
          :value="f.fieldPath"
          :aria-label="'显示' + f.label"
        >
        {{ heading(f) }}
      </label>
    </div>
    <div class="tools">
      <button type="submit">
        {{ confirming ? "确认并查询" : "应用参数" }}
      </button>
      <button
        type="button"
        @click="clear"
      >
        清空参数
      </button>
      <span
        v-if="error"
        role="alert"
        class="tool-error"
      >{{ error }}</span>
      <span
        v-else-if="dirty && !confirming"
        role="status"
      >参数改动尚未应用，结果仍按上次条件显示。</span>
    </div>
  </form>
</template>

<style scoped>
.parameters { display: grid; gap: 8px; margin-top: 12px; padding-top: 12px; border-top: 1px solid var(--c-line); font-size: 13px; }
.tools, .columns, .inputs { display: flex; align-items: center; flex-wrap: wrap; gap: 6px 12px; min-width: 0; }
.columns { max-height: 9rem; overflow: auto; }
label { display: flex; align-items: center; gap: 5px; min-height: 30px; overflow-wrap: anywhere; }
input[type=checkbox] { flex: none; margin: 0; width: 15px; height: 15px; accent-color: var(--c-ink); }
.line { display: grid; gap: 6px; align-items: center; grid-template-columns: minmax(0, 1.35fr) minmax(0, 1fr) minmax(0, 2fr) auto; }
.line > button { grid-column: 4; }
span { color: var(--c-text-2); font-size: 12px; overflow-wrap: anywhere; }
.tool-error { color: var(--c-alarm); }
button, select, input:not([type=checkbox]) {
  min-width: 0; min-height: 34px; padding: 4px 8px; border: 1px solid var(--c-line-strong);
  background: var(--c-surface); color: var(--c-text); border-radius: 3px;
}
.inputs :is(input, select) { flex: 1 1 88px; max-width: 100%; font-family: var(--font-mono); }
button { cursor: pointer; }
button:disabled { color: var(--c-text-2); cursor: default; }
button[type=submit] { background: var(--c-ink); color: white; border-color: var(--c-ink); padding-inline: 14px; }
@media (max-width: 900px), (min-width: 1081px) and (max-width: 1250px) {
  .line { grid-template-columns: minmax(0, 1fr) auto; padding-block: 4px; border-bottom: 1px solid var(--c-line); }
  .line > button { grid-column: 2; justify-self: end; }
  .line > select:first-child, .inputs { grid-column: 1 / -1; }
}
</style>
