<script setup lang="ts">
import { computed } from "vue";
import type { components } from "@/api/generated/schema";

type RuleFact = components["schemas"]["ModuleRuleFactDef"];
type ConditionNode = Record<string, unknown>;

const props = defineProps<{
  modelValue: ConditionNode;
  facts: RuleFact[];
  disabled?: boolean;
}>();
const emit = defineEmits<{ "update:modelValue": [value: ConditionNode] }>();

const kind = computed(() => {
  if (props.modelValue.always === true) return "always";
  if (Array.isArray(props.modelValue.all)) return "all";
  if (Array.isArray(props.modelValue.any)) return "any";
  if (props.modelValue.not && typeof props.modelValue.not === "object") return "not";
  return "fact";
});
const factKey = computed(() => String(props.modelValue.fact ?? props.facts[0]?.key ?? ""));
const selectedFact = computed(() => props.facts.find((fact) => fact.key === factKey.value));
const operator = computed(() => String(props.modelValue.op ?? operatorsFor(selectedFact.value?.type)[0]?.code ?? "eq"));
const relativeDays = computed(() => ["within_last_days", "within_next_days"].includes(operator.value));
const children = computed(() => {
  const group = kind.value === "all" ? props.modelValue.all : props.modelValue.any;
  return Array.isArray(group) ? (group as ConditionNode[]) : [];
});
const noValueOperators = new Set(["is_empty", "not_empty", "is_true", "is_false"]);
const arrayOperators = new Set(["in", "not_in", "between", "contains_any", "contains_all"]);

function operatorsFor(type?: RuleFact["type"]): Array<{ code: string; label: string }> {
  const options: Record<string, Array<{ code: string; label: string }>> = {
    STRING: [
      { code: "eq", label: "等于" }, { code: "ne", label: "不等于" },
      { code: "in", label: "属于其中" }, { code: "not_in", label: "不属于其中" },
      { code: "contains", label: "包含文本" }, { code: "starts_with", label: "以文本开头" },
      { code: "is_empty", label: "为空" }, { code: "not_empty", label: "不为空" },
    ],
    DICT: [
      { code: "eq", label: "等于" }, { code: "ne", label: "不等于" },
      { code: "in", label: "属于其中" }, { code: "not_in", label: "不属于其中" },
      { code: "is_empty", label: "为空" }, { code: "not_empty", label: "不为空" },
    ],
    DICT_SET: [
      { code: "contains_any", label: "包含任一项" }, { code: "contains_all", label: "包含全部" },
      { code: "is_empty", label: "为空" }, { code: "not_empty", label: "不为空" },
    ],
    NUMBER: [], INTEGER: [], MONEY: [],
    DATE: [], DATETIME: [],
    BOOLEAN: [
      { code: "is_true", label: "为真" }, { code: "is_false", label: "为假" },
    ],
    ORG: [], LOCATION: [], CLASS: [], PERSON: [],
  };
  const numeric = [
    { code: "eq", label: "等于" }, { code: "ne", label: "不等于" },
    { code: "gt", label: "大于" }, { code: "gte", label: "大于等于" },
    { code: "lt", label: "小于" }, { code: "lte", label: "小于等于" },
    { code: "between", label: "介于两值之间" },
    { code: "is_empty", label: "为空" }, { code: "not_empty", label: "不为空" },
  ];
  const date = [
    { code: "before", label: "早于" }, { code: "after", label: "晚于" },
    { code: "between", label: "介于两值之间" },
    { code: "within_last_days", label: "最近 N 天" }, { code: "within_next_days", label: "未来 N 天" },
    { code: "is_empty", label: "为空" }, { code: "not_empty", label: "不为空" },
  ];
  const relation: Record<string, Array<{ code: string; label: string }>> = {
    ORG: [
      { code: "eq", label: "等于" }, { code: "in", label: "属于其中" },
      { code: "under", label: "属于下级组织" }, { code: "has_type", label: "具有组织类型" },
      { code: "has_tag", label: "具有组织标签" }, { code: "is_empty", label: "为空" },
      { code: "not_empty", label: "不为空" },
    ],
    LOCATION: [
      { code: "eq", label: "等于" }, { code: "in", label: "属于其中" },
      { code: "under", label: "位于下级位置" }, { code: "is_empty", label: "为空" },
      { code: "not_empty", label: "不为空" },
    ],
    CLASS: [
      { code: "eq", label: "等于" }, { code: "in", label: "属于其中" },
      { code: "under", label: "属于下级分类" },
    ],
    PERSON: [
      { code: "eq", label: "等于" }, { code: "in", label: "属于其中" },
      { code: "has_duty", label: "具有职务" }, { code: "has_qualification", label: "具备资格" },
      { code: "is_empty", label: "为空" }, { code: "not_empty", label: "不为空" },
    ],
  };
  if (type === "NUMBER" || type === "INTEGER" || type === "MONEY") return numeric;
  if (type === "DATE" || type === "DATETIME") return date;
  return relation[type ?? ""] ?? options[type ?? ""] ?? [];
}

function valueText(): string {
  const value = props.modelValue.value;
  if (Array.isArray(value)) return value.map(String).join(", ");
  return value === undefined || value === null ? "" : String(value);
}

function valueType(): string {
  if (selectedFact.value?.type === "INTEGER" || selectedFact.value?.type === "NUMBER" || selectedFact.value?.type === "MONEY") {
    return "number";
  }
  return "text";
}

function convertValue(text: string): unknown {
  // P2 §1.1：相对日期的比较值是天数，而不是 ISO 日期或时间。
  if (relativeDays.value) {
    const trimmed = text.trim();
    const days = Number(trimmed);
    return /^\d+$/.test(trimmed) && Number.isSafeInteger(days) ? days : text;
  }
  const type = selectedFact.value?.type;
  if (type === "INTEGER") return Number.parseInt(text, 10);
  if (type === "NUMBER" || type === "MONEY") return Number(text);
  return text;
}

function updateValue(text: string): void {
  let value: unknown = convertValue(text);
  if (arrayOperators.has(operator.value)) value = text.split(",").map((item) => convertValue(item.trim()));
  emit("update:modelValue", { ...props.modelValue, value });
}

function setKind(value: string): void {
  if (value === "always") {
    emit("update:modelValue", { always: true });
  } else if (value === "all" || value === "any") {
    emit("update:modelValue", { [value]: [emptyChild()] });
  } else if (value === "not") {
    emit("update:modelValue", { not: emptyChild() });
  } else {
    const fact = props.facts[0];
    const op = operatorsFor(fact?.type)[0]?.code ?? "eq";
    emit("update:modelValue", { fact: fact?.key ?? "", op, ...(noValueOperators.has(op) ? {} : { value: "" }) });
  }
}

function emptyChild(): ConditionNode {
  const fact = props.facts[0];
  if (!fact) return { always: true };
  const op = operatorsFor(fact.type)[0]?.code ?? "eq";
  return { fact: fact.key, op, ...(noValueOperators.has(op) ? {} : { value: "" }) };
}

function updateFact(value: string): void {
  const fact = props.facts.find((item) => item.key === value);
  const op = operatorsFor(fact?.type)[0]?.code ?? "eq";
  emit("update:modelValue", { fact: value, op, ...(noValueOperators.has(op) ? {} : { value: "" }) });
}

function updateOperator(value: string): void {
  emit("update:modelValue", {
    fact: factKey.value,
    op: value,
    ...(noValueOperators.has(value) ? {} : { value: arrayOperators.has(value) ? [] : "" }),
  });
}

function updateChild(index: number, value: ConditionNode): void {
  const next = children.value.slice();
  next[index] = value;
  emit("update:modelValue", { [kind.value]: next });
}

function addChild(): void {
  emit("update:modelValue", { [kind.value]: [...children.value, emptyChild()] });
}

function removeChild(index: number): void {
  emit("update:modelValue", { [kind.value]: children.value.filter((_, item) => item !== index) });
}

function updateNot(value: ConditionNode): void {
  emit("update:modelValue", { not: value });
}
</script>

<template>
  <div class="condition-node">
    <div class="condition-line">
      <el-select
        v-if="facts.length > 0"
        :model-value="kind"
        :disabled="disabled"
        aria-label="条件类型"
        class="condition-kind"
        @update:model-value="setKind"
      >
        <el-option
          label="事实条件"
          value="fact"
        />
        <el-option
          label="全部满足"
          value="all"
        />
        <el-option
          label="任一满足"
          value="any"
        />
        <el-option
          label="取反"
          value="not"
        />
        <el-option
          label="始终满足"
          value="always"
        />
      </el-select>
      <template v-if="kind === 'fact' && facts.length > 0">
        <el-select
          :model-value="factKey"
          :disabled="disabled"
          aria-label="事实字段"
          class="condition-field"
          @update:model-value="updateFact"
        >
          <el-option
            v-for="fact in facts"
            :key="fact.key"
            :label="`${fact.label} · ${fact.key}`"
            :value="fact.key"
          />
        </el-select>
        <el-select
          :model-value="operator"
          :disabled="disabled"
          aria-label="条件运算"
          class="condition-operator"
          @update:model-value="updateOperator"
        >
          <el-option
            v-for="item in operatorsFor(selectedFact?.type)"
            :key="item.code"
            :label="item.label"
            :value="item.code"
          />
        </el-select>
        <el-input
          v-if="!noValueOperators.has(operator)"
          :model-value="valueText()"
          :type="arrayOperators.has(operator) ? 'textarea' : 'text'"
          :inputmode="relativeDays ? 'numeric' : valueType() === 'number' ? 'decimal' : undefined"
          :disabled="disabled"
          :placeholder="relativeDays ? '非负整数天数' : arrayOperators.has(operator) ? '多个值以英文逗号分隔' : '条件值'"
          aria-label="条件值"
          class="condition-value"
          @update:model-value="updateValue"
        />
      </template>
      <span
        v-else-if="kind === 'always'"
        class="condition-fixed"
      >始终满足</span>
      <span
        v-else-if="facts.length === 0"
        class="condition-fixed"
      >此类型暂未声明事实字段，只能使用兜底条件</span>
    </div>
    <div
      v-if="kind === 'all' || kind === 'any'"
      class="condition-children"
    >
      <div
        v-for="(child, index) in children"
        :key="index"
        class="condition-child"
      >
        <span class="group-word">{{ kind === "all" ? "且" : "或" }}</span>
        <ConditionTreeEditor
          :model-value="child"
          :facts="facts"
          :disabled="disabled"
          @update:model-value="updateChild(index, $event)"
        />
        <el-button
          v-if="!disabled"
          text
          type="danger"
          @click="removeChild(index)"
        >
          移除
        </el-button>
      </div>
      <el-button
        v-if="!disabled"
        text
        @click="addChild"
      >
        增加条件
      </el-button>
    </div>
    <div
      v-if="kind === 'not' && modelValue.not && typeof modelValue.not === 'object'"
      class="condition-child"
    >
      <span class="group-word">不满足</span>
      <ConditionTreeEditor
        :model-value="modelValue.not as ConditionNode"
        :facts="facts"
        :disabled="disabled"
        @update:model-value="updateNot"
      />
    </div>
  </div>
</template>

<style scoped>
.condition-node { min-width: 0; }
.condition-line, .condition-child { display: flex; min-width: 0; align-items: center; gap: 8px; }
.condition-children { display: grid; gap: 8px; margin: 8px 0 0 14px; padding-left: 12px; border-left: 2px solid var(--c-line); }
.condition-kind { width: 138px; flex: 0 0 auto; }
.condition-field { width: min(290px, 30%); }
.condition-operator { width: 150px; flex: 0 0 auto; }
.condition-value { min-width: 100px; }
.group-word { flex: 0 0 auto; color: var(--c-text-2); font-size: 12px; }
.condition-fixed { color: var(--c-text-2); }
</style>
