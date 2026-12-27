<script setup lang="ts">
import { computed, reactive, ref, watch } from "vue";
import { useQuery } from "@tanstack/vue-query";
import { importClasses, type ImportClass } from "@/api/imports";
import { errorMessage } from "@/api/problem";

const props = defineProps<{
  criticality: boolean;
  disabled: boolean;
  equipment: boolean;
  fieldError: (key: string) => string | undefined;
  batchInvalid: boolean;
}>();
const mode = defineModel<string>("mode", { required: true });
const batch = defineModel<string>("batch", { required: true });
const equipmentClass = defineModel<ImportClass>();
const ids = ref<string[]>([]);
const labels = ["专业分类", "设备大类", "设备子类"];

function select(index: number, item?: ImportClass): void {
  // 上级改变时同步清除所有下级，不保留原子类的模板或确认资格。
  ids.value = [...ids.value.slice(0, index), item?.id ?? ""];
  equipmentClass.value = index === labels.length - 1 ? item : undefined;
}

const levels = labels.map((label, index) => {
  const parent = computed(() => ids.value[index - 1] || undefined);
  const enabled = computed(() => !props.criticality && (index === 0 || Boolean(parent.value)));
  const query = useQuery({
    queryKey: computed(() => ["imports", "classes", index, parent.value] as const),
    queryFn: ({ queryKey }) => importClasses(queryKey[3]),
    enabled,
    refetchOnMount: "always",
    refetchOnReconnect: false,
  });
  const options = computed(() => {
    if (!enabled.value || !query.isSuccess.value || query.isPaused.value || query.isFetching.value) return [];
    return (query.data.value ?? []).filter((item) => item.enabled && item.id && item.level === index + 1
      && (item.parentId || undefined) === parent.value);
  });
  watch(options, (items) => {
    if (ids.value[index] && !items.some((item) => item.id === ids.value[index])) select(index);
  });
  const hint = computed(() => {
    if (!enabled.value) return "请先选择" + labels[index - 1];
    if (query.isPaused.value) return "网络已断开";
    if (query.isFetching.value) return "读取分类中…";
    if (query.isError.value) return "分类读取失败";
    if (!options.value.length) return "当前范围内无可用" + label;
    return "请选择" + label;
  });
  return reactive({
    label, options, hint, error: query.error, paused: query.isPaused,
    retry: () => query.refetch(),
    change: (event: Event) => select(index, options.value.find((item) => item.id === (event.target as HTMLSelectElement).value)),
  });
});
</script>

<template>
  <div
    v-for="(level, index) in (criticality ? [] : levels)"
    :key="level.label"
    class="class-field"
  >
    <label>
      {{ level.label }} <span
        class="tool-error"
        aria-hidden="true"
      >*</span>
      <select
        :value="ids[index] ?? ''"
        :aria-label="level.label"
        :disabled="disabled || !level.options.length"
        required
        @change="level.change"
      >
        <option value="">{{ level.hint }}</option>
        <option
          v-for="item in level.options"
          :key="item.id"
          :value="item.id"
        >
          {{ item.name }}{{ item.code ? ' · ' + item.code : '' }}
        </option>
      </select>
    </label>
    <span
      v-if="level.error || level.paused"
      class="tool-error"
      role="alert"
    >
      {{ level.error ? errorMessage(level.error) : "联网后请重试。" }}
      <el-button
        link
        :disabled="disabled"
        @click="level.retry()"
      >
        重试
      </el-button>
    </span>
    <span
      v-if="fieldError('classId') && index === levels.length - 1"
      role="alert"
      class="tool-error"
    >{{ fieldError('classId') }}</span>
  </div>
  <div
    v-if="equipment || criticality"
    class="mode-row"
  >
    <fieldset :disabled="disabled">
      <legend>
        导入方式 <span
          class="tool-error"
          aria-hidden="true"
        >*</span>
      </legend>
      <label>
        <input
          v-model="mode"
          type="radio"
          name="mode"
          value="INITIAL"
        >
        {{ criticality ? '同批首次建库' : '首次建库 / 原批重试' }}
      </label>
      <label>
        <input
          v-model="mode"
          type="radio"
          name="mode"
          value="UPDATE"
        >
        {{ criticality ? '已有实物追加评估' : '按设备编码更新' }}
      </label>
      <span
        v-if="fieldError('mode')"
        class="tool-error"
      >{{ fieldError('mode') }}</span>
    </fieldset>
    <label
      v-if="mode === 'INITIAL'"
      class="batch"
    >
      建库批次 <span
        class="tool-error"
        aria-hidden="true"
      >*</span>
      <input
        v-model="batch"
        class="font-mono"
        aria-label="建库批次"
        :disabled="disabled"
        autocomplete="off"
        :aria-invalid="!!batch && batchInvalid"
        placeholder="请填写批次，重试沿用原值"
        required
      >
      <span
        v-if="batch && batchInvalid"
        role="alert"
        class="tool-error"
      >
        请填写 1–64 个汉字、字母、数字、下划线、短横线或点。
      </span>
      <span
        v-else-if="fieldError('batchCode')"
        class="tool-error"
      >{{ fieldError('batchCode') }}</span>
    </label>
  </div>
  <p class="instruction">
    <template v-if="criticality">
      <template v-if="mode === 'INITIAL'">
        填本人同批 T07 建库批次和原表位号，设备编码和版本留空。
      </template>
      <template v-else-if="mode === 'UPDATE'">
        按永久设备编码、当前设备版本和位号追加评估，不填批次。请先核实在装实物。
      </template>
      <template v-else>
        先选导入方式。
      </template>
      切换方式或批次后请重新下载模板。保留表头和模板校验列，从第 3 行填写五项分数。评估人工号按文本填写，保留前导零。
      评估日期按上海自然日填写，每台每天一份。追加日期须晚于最新评估，不能填未来日期。
    </template>
    <template v-else-if="!equipment">
      请按所选子类填写。切换子类后请重新下载模板。
    </template>
    <template v-else-if="mode === 'INITIAL'">
      首次建库按批次和位号生成设备编码。重试请沿用原批次，已成功且内容相同的行只回读原回执。
    </template>
    <template v-else-if="mode === 'UPDATE'">
      请填永久设备编码、版本和位号。留空的可选字段保留原值。不能用旧表更换实物或调整归属。
    </template>
    <template v-else>
      请选择导入方式。位号代表位置，不能代替设备编码。
    </template>
    <template v-if="equipment">
      切换子类或方式后请重新下载模板。
    </template>
  </p>
</template>

<style scoped>
.class-field { min-width: 0; font-size: 14px; color: var(--c-text-2); }
select {
  margin-top: 8px;
  width: 100%;
  display: block;
  height: 32px;
  padding-inline: 8px;
  color: var(--c-text);
  border: 1px solid var(--c-line-strong);
  background: var(--c-surface);
  border-radius: 3px;
}
select:disabled { color: var(--c-text-3); border-color: var(--c-line); }
.mode-row { display: flex; flex-wrap: wrap; align-items: flex-start; gap: 14px 32px; }
.mode-row, .instruction { grid-column: 1 / -1; margin: 0; }
fieldset { border: 0; margin: 0; padding: 0; min-width: 0; }
legend { padding: 0; margin-bottom: 6px; color: var(--c-text-2); }
fieldset label { display: inline-flex; align-items: center; min-height: 32px; margin-right: 18px; gap: 6px; }
input[type="radio"] { accent-color: var(--c-ink); margin: 0; }
.batch { color: var(--c-text-2); width: min(100%, 300px); }
.batch input { display: block; border: 1px solid var(--c-line-strong); border-radius: 3px; width: 100%; height: 32px; margin-top: 6px; padding-inline: 10px; color: var(--c-text); background: var(--c-surface); }
.instruction { color: var(--c-text-2); line-height: 1.6; font-size: 13px; }
</style>
