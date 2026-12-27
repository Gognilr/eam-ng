<script setup lang="ts">
import { reactive, ref, toRaw } from "vue";
import type { InspectionSchema as S } from "@/api/inspection";
import { itemTypes, layers, levels, photoRules, states } from "../labels";
import { checkError } from "../standard-input";

const props = defineProps<{
  original?: S["CheckDefinition"];
  options: S["CheckOptions"];
  initialLayer?: S["CheckDefinition"]["layer"];
}>();
const emit = defineEmits<{ save: [S["CheckDefinition"]]; cancel: [] }>();
const item = reactive<S["CheckDefinition"]>(
  props.original
    ? structuredClone(toRaw(props.original))
    : {
        code: "",
        name: "",
        itemType: "OBSERVE",
        layer: props.initialLayer ?? "PATROL",
        applicableStates: [],
        points: [],
        phenomena: [],
        photoRule: "ON_ABNORMAL",
        sort: 0,
        enabled: true,
      },
);
const validation = ref("");
const phenomenon = ref("");
const leakKinds = { DYNAMIC: "动密封", STATIC: "静密封" };
const limits = {
  alarmLow: "报警下限",
  warnLow: "预警下限",
  warnHigh: "预警上限",
  alarmHigh: "报警上限",
} as const;

function addPhenomenon() {
  if (!phenomenon.value || item.phenomena.some((row) => row.code === phenomenon.value)) return;
  item.phenomena.push({ code: phenomenon.value });
  phenomenon.value = "";
}

function submit() {
  const measurement = item.itemType === "MEASURE";
  const count = item.itemType === "COUNT";
  const number = (value: number | undefined) =>
    typeof value === "number" && Number.isFinite(value) ? value : undefined;
  const body: S["CheckDefinition"] = {
    ...item,
    code: item.code.trim(),
    name: item.name.trim(),
    sort: number(item.sort) ?? 0,
    unitCode: measurement ? item.unitCode || undefined : undefined,
    warnLow: measurement ? number(item.warnLow) : undefined,
    warnHigh: measurement ? number(item.warnHigh) : undefined,
    alarmLow: measurement ? number(item.alarmLow) : undefined,
    alarmHigh: measurement ? number(item.alarmHigh) : undefined,
    trendRiseCount: measurement ? number(item.trendRiseCount) : undefined,
    trendRatePct: measurement ? number(item.trendRatePct) : undefined,
    countLevel: count ? item.countLevel || undefined : undefined,
    leakKind: count ? item.leakKind || undefined : undefined,
    methodCode: item.methodCode || undefined,
    phenomena:
      item.itemType === "OBSERVE"
        ? item.phenomena.map((row) => ({
            code: row.code,
            level: row.level || undefined,
          }))
        : [],
    points: item.points.map((point) => ({ code: point.code.trim(), name: point.name.trim() })),
    applicableStates: [...item.applicableStates],
  };
  validation.value = checkError(body);
  if (!validation.value) emit("save", body);
}
</script>

<template>
  <form
    class="inspection-stack"
    @submit.prevent="submit"
  >
    <div class="inspection-grid">
      <label
        >编码<input
          v-model.trim="item.code"
          maxlength="40"
          required
      /></label>
      <label
        >名称<input
          v-model.trim="item.name"
          maxlength="100"
          required
      /></label>
      <label
        >检查层次
        <select v-model="item.layer">
          <option
            v-for="(name, code) in layers"
            :key="code"
            :value="code"
          >
            {{ name }}
          </option>
        </select>
      </label>
      <label
        >检查类型
        <select v-model="item.itemType">
          <option
            v-for="(name, code) in itemTypes"
            :key="code"
            :value="code"
          >
            {{ name }}
          </option>
        </select>
      </label>
      <label
        >检查方法
        <select v-model="item.methodCode">
          <option value="">未指定</option>
          <option
            v-if="item.methodCode && !options.methods?.some((row) => row.code === item.methodCode)"
            :value="item.methodCode"
          >
            原方法（当前选项不可用）
          </option>
          <option
            v-for="method in options.methods"
            :key="method.code"
            :value="method.code"
          >
            {{ method.name }}
          </option>
        </select>
      </label>
      <label
        >工具<input
          v-model.trim="item.tool"
          maxlength="100"
      /></label>
      <label
        >参考仪表位号<input
          v-model.trim="item.refTag"
          maxlength="50"
      /></label>
      <label
        >拍照规则
        <select v-model="item.photoRule">
          <option
            v-for="(name, code) in photoRules"
            :key="code"
            :value="code"
          >
            {{ name }}
          </option>
        </select>
      </label>
      <label
        >排序<input
          v-model.number="item.sort"
          type="number"
          step="1"
          required
      /></label>
    </div>
    <fieldset>
      <legend>适用设备状态</legend>
      <div class="inspection-line">
        <label
          v-for="(name, code) in states"
          :key="code"
          ><input
            v-model="item.applicableStates"
            type="checkbox"
            :value="code"
          />{{ name }}</label
        >
      </div>
    </fieldset>
    <fieldset
      v-if="item.itemType === 'MEASURE'"
      class="inspection-grid"
    >
      <legend>计量、限值与趋势</legend>
      <label
        >计量单位
        <select
          v-model="item.unitCode"
          required
        >
          <option value="">请选择</option>
          <option
            v-if="item.unitCode && !options.units?.some((row) => row.code === item.unitCode)"
            :value="item.unitCode"
          >
            原单位（当前选项不可用）
          </option>
          <option
            v-for="unit in options.units"
            :key="unit.code"
            :value="unit.code"
          >
            {{ unit.name }}
          </option>
        </select>
      </label>
      <label
        v-for="(name, field) in limits"
        :key="field"
        >{{ name
        }}<input
          v-model.number="item[field]"
          type="number"
          step="any"
      /></label>
      <label
        >连续上升次数<input
          v-model.number="item.trendRiseCount"
          type="number"
          min="1"
          step="1"
      /></label>
      <label
        >变化率（%）<input
          v-model.number="item.trendRatePct"
          type="number"
          step="any"
      /></label>
    </fieldset>
    <fieldset
      v-if="item.itemType === 'COUNT'"
      class="inspection-grid"
    >
      <legend>计数与两率口径</legend>
      <label
        >计数异常等级
        <select
          v-model="item.countLevel"
          required
        >
          <option value="">请选择</option>
          <option
            v-for="(name, code) in levels"
            :key="code"
            :value="code"
          >
            {{ name }}
          </option>
        </select>
      </label>
      <label
        >泄漏分类
        <select v-model="item.leakKind">
          <option value="">未指定</option>
          <option
            v-for="(name, code) in leakKinds"
            :key="code"
            :value="code"
          >
            {{ name }}
          </option>
        </select>
      </label>
    </fieldset>
    <fieldset
      v-if="item.itemType === 'OBSERVE'"
      class="inspection-stack"
    >
      <legend>异常现象</legend>
      <p v-if="!options.phenomena?.length">当前没有可选异常现象，请核对巡检字典配置。</p>
      <div
        v-for="(row, index) in item.phenomena"
        :key="row.code"
        class="inspection-line"
      >
        <span>{{
          options.phenomena?.find((option) => option.code === row.code)?.name ??
          "原现象（当前选项不可用）"
        }}</span>
        <label
          >等级
          <select v-model="row.level">
            <option value="">使用字典等级</option>
            <option
              v-for="(name, code) in levels"
              :key="code"
              :value="code"
            >
              {{ name }}
            </option>
          </select>
        </label>
        <button
          type="button"
          @click="item.phenomena.splice(index, 1)"
        >
          移除现象
        </button>
      </div>
      <div
        v-if="options.phenomena?.length"
        class="inspection-line"
      >
        <select
          v-model="phenomenon"
          aria-label="待添加异常现象"
        >
          <option value="">选择现象</option>
          <option
            v-for="option in options.phenomena"
            :key="option.code"
            :value="option.code"
          >
            {{ option.name }}
          </option>
        </select>
        <button
          type="button"
          :disabled="!phenomenon"
          @click="addPhenomenon"
        >
          添加现象
        </button>
      </div>
    </fieldset>
    <fieldset class="inspection-stack">
      <legend>测点</legend>
      <div
        v-for="(point, index) in item.points"
        :key="index"
        class="inspection-line"
      >
        <label
          >测点编码
          <input
            v-model.trim="point.code"
            maxlength="20"
            required
        /></label>
        <label
          >测点名称
          <input
            v-model.trim="point.name"
            maxlength="100"
            required
        /></label>
        <button
          type="button"
          @click="item.points.splice(index, 1)"
        >
          移除测点
        </button>
      </div>
      <button
        type="button"
        @click="item.points.push({ code: '', name: '' })"
      >
        添加测点
      </button>
    </fieldset>
    <label
      ><input
        v-model="item.enabled"
        type="checkbox"
      />启用此检查项</label
    >
    <p
      v-if="validation"
      role="alert"
    >
      {{ validation }}
    </p>
    <div class="inspection-line">
      <button
        type="submit"
        class="inspection-primary"
      >
        保存检查项
      </button>
      <button
        type="button"
        @click="emit('cancel')"
      >
        取消
      </button>
    </div>
  </form>
</template>
