<script setup lang="ts">
import { computed, reactive, ref, watch } from "vue";
import { useQuery, useQueryClient } from "@tanstack/vue-query";
import { ElMessage } from "element-plus";
import { errorMessage } from "@/api/problem";
import {
  createRuleBatchSimulation,
  createRuleVersion,
  getRuleSet,
  getRuleSimulation,
  getRuleSimulationDifferences,
  listRuleTypes,
  publishRuleVersion,
  simulateRuleVersion,
  updateRuleVersion,
  validateRuleVersion,
  type RuleSetType,
} from "@/api/rule";
import type { components } from "@/api/generated/schema";
import { useAuthStore } from "@/app/stores/auth";
import ConditionTreeEditor from "../components/ConditionTreeEditor.vue";

type RuleVersion = components["schemas"]["RuleVersionView"];
type RuleRowView = components["schemas"]["RuleRowView"];
type RuleOutput = components["schemas"]["ModuleRuleOutputDef"];
type RuleCondition = Record<string, unknown>;
type RuleRowDraft = {
  id?: string;
  name: string;
  condition: RuleCondition;
  outputs: Record<string, unknown>;
  enabled: boolean;
  remark: string;
};

const auth = useAuthStore();
const queryClient = useQueryClient();
const selectedTypeCode = ref("");
const selectedVersionId = ref("");
const pending = ref(false);
const changeNote = ref("");
const effectiveAt = ref<string | null>(null);
const historicalDocId = ref("");
const simulationJobId = ref("");
const decision = ref<components["schemas"]["Decision"]>();
const rows = ref<RuleRowDraft[]>([]);
const manualFacts = reactive<Record<string, string>>({});
const typesQuery = useQuery({ queryKey: ["rule", "types"], queryFn: listRuleTypes });
const types = computed(() => typesQuery.data.value ?? []);
const selectedType = computed<RuleSetType | undefined>(
  () => types.value.find((item) => item.code === selectedTypeCode.value),
);
const detailQuery = useQuery({
  queryKey: computed(() => ["rule", "set", selectedTypeCode.value]),
  queryFn: () => getRuleSet(selectedTypeCode.value),
  enabled: computed(() => selectedTypeCode.value.length > 0),
});
const detail = computed(() => detailQuery.data.value);
const versions = computed(() => detail.value?.versions ?? []);
const draftVersion = computed(() => versions.value.find((version) => version.status === "DRAFT"));
const selectedVersion = computed<RuleVersion | undefined>(
  () => versions.value.find((version) => version.id === selectedVersionId.value)
    ?? draftVersion.value
    ?? versions.value.find((version) => version.id === detail.value?.currentVersionId),
);
const canEdit = computed(() => auth.can("sys:rule:edit"));
const canPublish = computed(() => auth.can("sys:rule:publish"));
const editable = computed(() => canEdit.value && selectedVersion.value?.status === "DRAFT");
const canCreateDraft = computed(
  () => canEdit.value && Boolean(selectedTypeCode.value) && !draftVersion.value,
);
const unsupportedOutputNotices = computed<string[]>(() => {
  const outputs = selectedType.value?.outputs ?? [];
  const notices: string[] = [];
  if (outputs.some((output) => output.type === "JSON")) {
    notices.push("此规则类型声明了 JSON 输出，但尚未提供可执行的 JSON Schema；服务器会拒绝保存和发布。");
  }
  if (outputs.some((output) => output.type === "APPROVER_SPEC")) {
    notices.push("审批人策略输出结构尚未明确（Q-110）；服务器会拒绝保存和发布。USERS 指定人员配置需待契约补齐后增加醒目提示。");
  }
  return notices;
});
const hasUnsupportedOutput = computed(() => unsupportedOutputNotices.value.length > 0);
const factEntries = computed(() => selectedType.value?.facts ?? []);
const outputEntries = computed(() => selectedType.value?.outputs ?? []);
const singleFacts = computed(() => {
  const result: Record<string, unknown> = {};
  for (const fact of factEntries.value) {
    const key = fact.key;
    if (!key) continue;
    const raw = manualFacts[key];
    if (raw === undefined || raw === "") continue;
    if (["NUMBER", "MONEY"].includes(fact.type ?? "")) result[key] = Number(raw);
    else if (fact.type === "INTEGER") result[key] = Number.parseInt(raw, 10);
    else if (fact.type === "BOOLEAN") result[key] = raw === "true";
    else if (fact.type === "DICT_SET") result[key] = raw.split(",").map((value: string) => value.trim()).filter(Boolean);
    else result[key] = raw;
  }
  return result;
});

const simulationQuery = useQuery({
  queryKey: computed(() => ["rule", "simulation", simulationJobId.value]),
  queryFn: () => getRuleSimulation(simulationJobId.value),
  enabled: computed(() => simulationJobId.value.length > 0),
  refetchInterval: computed(() => (simulationJobId.value ? 5000 : false)),
});
const differencesQuery = useQuery({
  queryKey: computed(() => ["rule", "simulation-differences", simulationJobId.value]),
  queryFn: () => getRuleSimulationDifferences(simulationJobId.value),
  enabled: computed(() => simulationQuery.data.value?.status === "COMPLETED"),
});

watch(types, (items) => {
  if (!items.some((item) => item.code === selectedTypeCode.value)) {
    selectedTypeCode.value = items[0]?.code ?? "";
    selectedVersionId.value = "";
  }
}, { immediate: true });

watch(selectedTypeCode, () => {
  selectedVersionId.value = "";
  simulationJobId.value = "";
  decision.value = undefined;
});

watch([detail, selectedVersionId], ([currentDetail]) => {
  const selected = versions.value.find((version) => version.id === selectedVersionId.value)
    ?? draftVersion.value
    ?? versions.value.find((version) => version.id === currentDetail?.currentVersionId);
  if (!selected) {
    rows.value = [];
    changeNote.value = "";
    return;
  }
  if (selectedVersionId.value !== selected.id) selectedVersionId.value = selected.id ?? "";
  rows.value = (selected.rows ?? []).map((row: RuleRowView) => ({
    id: row.id ?? undefined,
    name: row.name ?? "",
    condition: cloneCondition(row.condition),
    outputs: { ...(row.outputs ?? {}) },
    enabled: row.enabled ?? true,
    remark: row.remark ?? "",
  }));
  changeNote.value = selected.changeNote ?? "";
  decision.value = undefined;
}, { immediate: true });

function cloneCondition(value: unknown): RuleCondition {
  if (value && typeof value === "object" && !Array.isArray(value)) {
    return JSON.parse(JSON.stringify(value)) as RuleCondition;
  }
  return { always: true };
}

function chooseType(type: RuleSetType): void {
  selectedTypeCode.value = type.code ?? "";
}

function chooseVersion(version: RuleVersion): void {
  selectedVersionId.value = version.id ?? "";
}

function createRow(condition: RuleCondition = { always: true }): RuleRowDraft {
  return {
    name: "",
    condition,
    outputs: Object.fromEntries(
      (selectedType.value?.outputs ?? []).map((output) => [output.key, defaultOutputValue(output)]),
    ),
    enabled: true,
    remark: "",
  };
}

function defaultOutputValue(output: RuleOutput): unknown {
  if (output.multiple) return [];
  if (output.type === "BOOLEAN") return false;
  if (["NUMBER", "INTEGER", "MONEY", "DURATION_MIN"].includes(output.type ?? "")) return 0;
  if (output.type === "JSON") return {};
  if (output.type === "APPROVER_SPEC") return {};
  return "";
}

function addRuleRow(): void {
  const fact = factEntries.value[0];
  const condition = fact
    ? { fact: fact.key, op: fact.type === "BOOLEAN" ? "is_true" : "eq", value: fact.type === "BOOLEAN" ? undefined : "" }
    : { always: true };
  const fallbackIndex = rows.value.findIndex((row) => row.condition.always === true);
  const row = createRow(condition);
  if (fallbackIndex >= 0) rows.value.splice(fallbackIndex, 0, row);
  else rows.value.push(row);
}

function addFallback(): void {
  rows.value.push(createRow({ always: true }));
}

function isFallback(row: RuleRowDraft, index: number): boolean {
  return index === rows.value.length - 1 && row.condition.always === true;
}

function removeRow(index: number): void {
  if (!rows.value[index] || isFallback(rows.value[index], index)) return;
  rows.value.splice(index, 1);
}

function outputText(value: unknown): string {
  if (value && typeof value === "object" && !Array.isArray(value)) {
    return JSON.stringify(value);
  }
  return Array.isArray(value) ? value.map(String).join(", ") : value === undefined || value === null ? "" : String(value);
}

function convertOutput(text: string, output: RuleOutput): unknown {
  const convert = (value: string): unknown => {
    if (["NUMBER", "MONEY"].includes(output.type ?? "")) return Number(value);
    if (["INTEGER", "DURATION_MIN"].includes(output.type ?? "")) return Number.parseInt(value, 10);
    return value;
  };
  return output.multiple ? text.split(",").map((value) => convert(value.trim())).filter((value) => value !== "") : convert(text);
}

function updateOutput(row: RuleRowDraft, output: RuleOutput, text: string): void {
  if (text.trim() === "" && !output.multiple) {
    delete row.outputs[output.key ?? ""];
    return;
  }
  row.outputs[output.key ?? ""] = convertOutput(text, output);
}

function updateBooleanOutput(row: RuleRowDraft, output: RuleOutput, value: string): void {
  row.outputs[output.key ?? ""] = value === "true";
}

async function refreshDetail(): Promise<void> {
  await queryClient.invalidateQueries({ queryKey: ["rule", "set", selectedTypeCode.value] });
  await detailQuery.refetch();
}

async function createDraft(): Promise<void> {
  pending.value = true;
  try {
    const created = await createRuleVersion(selectedTypeCode.value, { changeNote: "创建规则草稿" });
    selectedVersionId.value = created.id ?? "";
    await refreshDetail();
    ElMessage.success("规则草稿已创建。");
  } catch (error) {
    ElMessage.error(errorMessage(error));
  } finally {
    pending.value = false;
  }
}

async function saveDraft(): Promise<void> {
  const version = selectedVersion.value;
  if (!version?.id || !version.hitPolicy || !editable.value || hasUnsupportedOutput.value) return;
  pending.value = true;
  try {
    await updateRuleVersion(version.id, {
      hitPolicy: version.hitPolicy as "FIRST" | "MERGE" | "COLLECT",
      rows: rows.value.map((row, index) => ({
        id: row.id,
        sequence: index + 1,
        name: row.name.trim() || undefined,
        condition: row.condition,
        outputs: row.outputs,
        enabled: row.enabled,
        remark: row.remark.trim() || undefined,
      })),
      changeNote: changeNote.value.trim() || undefined,
      version: version.version ?? 0,
    });
    await refreshDetail();
    ElMessage.success("规则草稿已保存。");
  } catch (error) {
    ElMessage.error(errorMessage(error));
  } finally {
    pending.value = false;
  }
}

async function validateDraft(): Promise<void> {
  const version = selectedVersion.value;
  if (!version?.id || hasUnsupportedOutput.value) return;
  pending.value = true;
  try {
    await validateRuleVersion(version.id);
    ElMessage.success("规则版本校验通过。");
  } catch (error) {
    ElMessage.error(errorMessage(error));
  } finally {
    pending.value = false;
  }
}

async function runSingleSimulation(): Promise<void> {
  const version = selectedVersion.value;
  if (!version?.id) return;
  pending.value = true;
  try {
    decision.value = await simulateRuleVersion(
      version.id,
      historicalDocId.value.trim()
        ? { docId: historicalDocId.value.trim() }
        : { facts: singleFacts.value },
    );
  } catch (error) {
    ElMessage.error(errorMessage(error));
  } finally {
    pending.value = false;
  }
}

async function runBatchSimulation(): Promise<void> {
  const version = selectedVersion.value;
  if (!version?.id) return;
  pending.value = true;
  try {
    const job = await createRuleBatchSimulation(version.id);
    simulationJobId.value = job.id ?? "";
    ElMessage.success("历史批量试算已排队。");
  } catch (error) {
    ElMessage.error(errorMessage(error));
  } finally {
    pending.value = false;
  }
}

async function publishDraft(): Promise<void> {
  const version = selectedVersion.value;
  if (!version?.id || hasUnsupportedOutput.value || !effectiveAt.value || !changeNote.value.trim()) return;
  pending.value = true;
  try {
    await publishRuleVersion(version.id, {
      effectiveFrom: effectiveAt.value,
      changeNote: changeNote.value.trim(),
      version: version.version ?? 0,
    });
    await refreshDetail();
    ElMessage.success("规则版本已发布。");
  } catch (error) {
    ElMessage.error(errorMessage(error));
  } finally {
    pending.value = false;
  }
}

function setFactValue(key: string, value: string): void {
  manualFacts[key] = value;
}
</script>

<template>
  <section class="rule-workspace">
    <aside class="rule-catalog panel">
      <header class="catalog-heading">
        <p class="eyebrow">
          RULE · CATALOG
        </p>
        <h1>规则集管理</h1>
      </header>
      <p
        v-if="typesQuery.isError.value"
        class="message error-note"
      >
        规则类型目录读取失败。
      </p>
      <p
        v-else-if="typesQuery.isLoading.value"
        class="message"
      >
        正在读取规则类型…
      </p>
      <p
        v-else-if="types.length === 0"
        class="message"
      >
        当前没有可配置的规则类型。
      </p>
      <template v-else>
        <button
          v-for="type in types"
          :key="type.code"
          type="button"
          class="type-row"
          :class="{ selected: type.code === selectedTypeCode }"
          @click="chooseType(type)"
        >
          <span class="type-name">{{ type.name }}</span>
          <span class="type-meta">{{ type.code }} · {{ type.docType }}</span>
        </button>
        <div
          v-if="versions.length"
          class="version-list"
        >
          <p class="version-heading">
            版本
          </p>
          <button
            v-for="version in versions"
            :key="version.id"
            type="button"
            class="version-row"
            :class="{ selected: version.id === selectedVersionId }"
            @click="chooseVersion(version)"
          >
            <span>版本 {{ version.versionNo }}</span>
            <span class="status-shape">{{ version.status === "DRAFT" ? "草稿" : version.status === "PUBLISHED" ? "已发布" : "已退役" }}</span>
          </button>
        </div>
      </template>
    </aside>

    <main class="rule-editor-area">
      <p
        v-if="detailQuery.isError.value"
        class="panel message error-note"
      >
        规则集读取失败，请重试。
      </p>
      <p
        v-else-if="detailQuery.isLoading.value"
        class="panel message"
      >
        正在读取规则集…
      </p>
      <section
        v-else-if="selectedType"
        class="rule-main"
      >
        <header class="page-head">
          <div>
            <p class="eyebrow">
              {{ selectedType.code }} · {{ selectedType.docType }}
            </p>
            <h2 class="page-heading">
              {{ selectedType.name }}
            </h2>
            <p class="page-note">
              {{ selectedType.specRef }} · {{ factEntries.length }} 项可用事实
            </p>
          </div>
          <el-button
            v-if="canCreateDraft"
            :disabled="pending"
            @click="createDraft"
          >
            {{ detail?.currentVersionId ? "创建后续草稿" : "创建首个草稿" }}
          </el-button>
        </header>

        <div
          v-if="!selectedVersion"
          class="panel message"
        >
          尚无规则集版本。创建草稿后可以维护第一版规则。
        </div>
        <template v-else>
          <div class="version-meta panel">
            <div>
              <span class="meta-label">当前查看</span>
              <strong>版本 {{ selectedVersion.versionNo }}</strong>
              <span class="status-shape">{{ selectedVersion.status }}</span>
            </div>
            <span class="meta-note">命中策略：{{ selectedVersion.hitPolicy }}</span>
          </div>

          <div
            v-for="notice in unsupportedOutputNotices"
            :key="notice"
            class="schema-note"
            role="status"
          >
            {{ notice }}
          </div>

          <div class="editor-columns">
            <section class="rules-panel panel">
              <div class="section-heading">
                <div>
                  <h3>规则行</h3>
                  <p>按从上到下的顺序匹配，命中策略以版本声明为准。</p>
                </div>
                <el-button
                  v-if="editable && factEntries.length"
                  text
                  @click="addRuleRow"
                >
                  增加规则行
                </el-button>
                <el-button
                  v-if="editable && !rows.some((row) => row.condition.always === true)"
                  text
                  @click="addFallback"
                >
                  添加兜底行
                </el-button>
              </div>
              <p
                v-if="factEntries.length === 0"
                class="scope-note"
              >
                此类型尚未声明事实字段，只能维护兜底规则。
              </p>
              <p
                v-if="rows.length === 0"
                class="empty-state"
              >
                当前草稿还没有规则行。添加兜底行后才能通过发布校验。
              </p>
              <div
                v-for="(row, index) in rows"
                :key="row.id ?? `new-${index}`"
                class="rule-row"
              >
                <div class="row-topline">
                  <span class="row-number font-mono">{{ String(index + 1).padStart(2, "0") }}</span>
                  <el-input
                    v-model="row.name"
                    :disabled="!editable"
                    placeholder="规则名称"
                    maxlength="100"
                  />
                  <el-switch
                    v-model="row.enabled"
                    :disabled="!editable"
                    active-text="启用"
                    inactive-text="停用"
                  />
                  <span
                    v-if="isFallback(row, index)"
                    class="fallback-badge"
                  >兜底行 · 固定在末尾</span>
                  <el-button
                    v-else-if="editable"
                    text
                    type="danger"
                    @click="removeRow(index)"
                  >
                    移除
                  </el-button>
                </div>
                <div class="row-fields">
                  <div class="condition-area">
                    <span class="field-label">条件</span>
                    <ConditionTreeEditor
                      v-model:model-value="row.condition"
                      :facts="factEntries"
                      :disabled="!editable || isFallback(row, index)"
                    />
                  </div>
                  <div class="output-area">
                    <span class="field-label">输出</span>
                    <div
                      v-for="(output, outputIndex) in outputEntries"
                      :key="output.key ?? outputIndex"
                      class="output-field"
                    >
                      <label :for="`output-${index}-${output.key}`">
                        {{ output.label }}<span
                          v-if="output.required"
                          class="required-mark"
                        > *</span>
                        <small>{{ output.key }} · {{ output.type }}<span v-if="output.multiple"> · 多值</span></small>
                      </label>
                      <el-select
                        v-if="output.type === 'BOOLEAN' && !output.multiple"
                        :model-value="String(row.outputs[output.key ?? ''] ?? false)"
                        :disabled="!editable"
                        @update:model-value="updateBooleanOutput(row, output, $event)"
                      >
                        <el-option
                          label="真"
                          value="true"
                        />
                        <el-option
                          label="假"
                          value="false"
                        />
                      </el-select>
                      <el-input
                        v-else
                        :id="`output-${index}-${output.key}`"
                        :model-value="outputText(row.outputs[output.key ?? ''])"
                        :type="['NUMBER', 'INTEGER', 'MONEY', 'DURATION_MIN'].includes(output.type ?? '') ? 'number' : 'text'"
                        :disabled="!editable || ['JSON', 'APPROVER_SPEC'].includes(output.type ?? '')"
                        :placeholder="output.multiple ? '多个值以英文逗号分隔' : '填写输出值'"
                        @update:model-value="updateOutput(row, output, $event)"
                      />
                    </div>
                    <el-input
                      v-model="row.remark"
                      :disabled="!editable"
                      placeholder="规则说明"
                      maxlength="300"
                    />
                  </div>
                </div>
              </div>
              <div
                v-if="editable"
                class="editor-actions"
              >
                <el-input
                  v-model="changeNote"
                  placeholder="版本变更说明"
                  maxlength="500"
                />
                <el-button
                  :disabled="pending || hasUnsupportedOutput"
                  @click="saveDraft"
                >
                  保存草稿
                </el-button>
                <el-button
                  :disabled="pending || hasUnsupportedOutput"
                  @click="validateDraft"
                >
                  校验
                </el-button>
              </div>
            </section>

            <aside class="simulation-panel panel">
              <div class="section-heading">
                <div>
                  <h3>试算</h3>
                  <p>试算仅读取当前版本或草稿，不会改写单据。</p>
                </div>
              </div>
              <template v-if="editable">
                <label
                  class="field-label"
                  for="history-doc-id"
                >已有单据 UUID</label>
                <el-input
                  id="history-doc-id"
                  v-model="historicalDocId"
                  placeholder="留空时使用手填事实"
                />
                <div
                  v-if="!historicalDocId.trim()"
                  class="fact-inputs"
                >
                  <label
                    v-for="(fact, factIndex) in factEntries"
                    :key="fact.key ?? factIndex"
                    class="fact-field"
                  >
                    <span>{{ fact.label }} <small>{{ fact.key }} · {{ fact.type }}</small></span>
                    <el-input
                      :model-value="manualFacts[fact.key ?? ''] ?? ''"
                      :placeholder="fact.description ?? '输入事实值'"
                      @update:model-value="setFactValue(fact.key ?? '', $event)"
                    />
                  </label>
                  <p
                    v-if="factEntries.length === 0"
                    class="scope-note"
                  >
                    此类型没有事实字段，试算将使用空事实集。
                  </p>
                </div>
                <el-button
                  :disabled="pending"
                  @click="runSingleSimulation"
                >
                  单张试算
                </el-button>
                <el-button
                  :disabled="pending || !detail?.currentVersionId"
                  @click="runBatchSimulation"
                >
                  历史批量试算
                </el-button>
              </template>
              <p
                v-else
                class="scope-note"
              >
                选择草稿版本后可试算；已发布版本仅供查看。
              </p>

              <section
                v-if="decision"
                class="result-block"
              >
                <h4>单张试算结果</h4>
                <p>命中规则行：<span class="font-mono">{{ decision.matchedRowIds?.join("、") || "无" }}</span></p>
                <pre>{{ JSON.stringify(decision.outputs, null, 2) }}</pre>
                <details>
                  <summary>查看逐条判断过程</summary>
                  <pre>{{ JSON.stringify(decision.trace, null, 2) }}</pre>
                </details>
              </section>

              <section
                v-if="simulationJobId"
                class="result-block"
              >
                <h4>历史批量试算</h4>
                <p v-if="simulationQuery.data.value">
                  状态：{{ simulationQuery.data.value.status }}
                </p>
                <p v-if="simulationQuery.data.value">
                  扫描 {{ simulationQuery.data.value.scannedCount }} 张，差异 {{ simulationQuery.data.value.differenceCount }} 张
                </p>
                <p
                  v-if="simulationQuery.data.value?.errorSummary"
                  class="error-note"
                >
                  {{ simulationQuery.data.value.errorSummary }}
                </p>
                <ul
                  v-if="differencesQuery.data.value?.items?.length"
                  class="difference-list"
                >
                  <li
                    v-for="item in differencesQuery.data.value.items"
                    :key="item.docId"
                  >
                    <span class="font-mono">{{ item.docId }}</span>
                    <span>{{ item.docType }} · {{ item.currentOutputs?.flowCode }} → {{ item.draftOutputs?.flowCode }}</span>
                  </li>
                </ul>
                <p
                  v-else-if="simulationQuery.data.value?.status === 'COMPLETED'"
                  class="scope-note"
                >
                  没有可见差异。
                </p>
              </section>
            </aside>
          </div>

          <footer
            v-if="editable && canPublish"
            class="publish-bar panel"
          >
            <el-input
              v-model="changeNote"
              placeholder="发布说明（必填）"
              maxlength="500"
            />
            <el-date-picker
              v-model="effectiveAt"
              type="datetime"
              value-format="YYYY-MM-DDTHH:mm:ssZ"
              placeholder="选择生效时间"
            />
            <el-button
              type="primary"
              :disabled="pending || hasUnsupportedOutput || !changeNote.trim() || !effectiveAt"
              @click="publishDraft"
            >
              发布版本
            </el-button>
          </footer>
        </template>
      </section>
    </main>
  </section>
</template>

<style scoped>
.rule-workspace { display: grid; grid-template-columns: 250px minmax(0, 1fr); align-items: start; gap: 16px; }
.rule-catalog { overflow: hidden; }
.catalog-heading, .section-heading { display: flex; align-items: center; justify-content: space-between; gap: 12px; padding: 14px; border-bottom: 1px solid var(--c-line); background: var(--c-surface-2); }
.catalog-heading { display: block; }
.catalog-heading h1 { margin: 0; font-size: 16px; }
.eyebrow { margin: 0 0 5px; color: var(--c-text-2); font-family: var(--font-mono); font-size: 10px; }
.type-row, .version-row { display: grid; width: 100%; gap: 5px; padding: 11px 14px; border: 0; border-bottom: 1px solid var(--c-line); background: var(--c-surface); color: var(--c-text); text-align: left; cursor: pointer; }
.type-row.selected, .version-row.selected { background: var(--c-ink-bg); box-shadow: inset 3px 0 var(--c-ink); }
.type-name { font-weight: 600; }
.type-meta, .version-row, .message, .page-note, .section-heading p, .scope-note, .empty-state, .meta-note { color: var(--c-text-2); font-size: 12px; }
.message { padding: 14px; }
.error-note { color: var(--c-alarm); }
.version-list { border-top: 1px solid var(--c-line-strong); }
.version-heading { margin: 0; padding: 10px 14px 5px; color: var(--c-text-2); font-size: 11px; }
.version-row { display: flex; justify-content: space-between; }
.status-shape { padding: 2px 6px; border: 1px solid var(--c-line-strong); border-radius: 2px; font-size: 11px; }
.rule-editor-area, .rule-main { min-width: 0; }
.page-head { display: flex; align-items: center; justify-content: space-between; gap: 16px; margin-bottom: 14px; }
.page-heading { font-size: 21px; }
.page-note { margin: 5px 0 0; }
.version-meta { display: flex; align-items: center; justify-content: space-between; padding: 11px 14px; margin-bottom: 14px; }
.version-meta > div { display: flex; align-items: center; gap: 10px; }
.meta-label { color: var(--c-text-2); font-size: 12px; }
.schema-note { padding: 10px 12px; margin-bottom: 12px; border-left: 3px solid var(--c-warn); background: var(--c-warn-bg); color: var(--c-warn-text); }
.editor-columns { display: grid; grid-template-columns: minmax(0, 1fr) minmax(290px, 350px); align-items: start; gap: 14px; }
.rules-panel, .simulation-panel { min-width: 0; }
.section-heading { align-items: flex-start; }
.section-heading h3 { margin: 0; font-size: 15px; }
.section-heading p { margin: 4px 0 0; }
.scope-note, .empty-state { padding: 0 14px; line-height: 1.5; }
.rule-row { padding: 13px 14px; border-bottom: 1px solid var(--c-line); }
.row-topline { display: flex; align-items: center; gap: 10px; margin-bottom: 12px; }
.row-number { flex: 0 0 auto; color: var(--c-text-2); }
.row-topline .el-input { max-width: 250px; }
.fallback-badge { margin-left: auto; padding: 4px 7px; border: 1px solid var(--c-line-strong); color: var(--c-text-2); font-size: 11px; }
.row-fields { display: grid; grid-template-columns: minmax(220px, 1fr) minmax(230px, 0.85fr); gap: 18px; }
.condition-area, .output-area { display: grid; align-content: start; gap: 9px; min-width: 0; }
.field-label { display: block; margin-bottom: 5px; color: var(--c-text-2); font-size: 12px; }
.output-field { display: grid; gap: 5px; }
.output-field label { font-size: 12px; }
.output-field small, .fact-field small { display: block; color: var(--c-text-3); font-family: var(--font-mono); font-size: 10px; }
.required-mark { color: var(--c-alarm); }
.editor-actions { position: sticky; bottom: 0; display: flex; gap: 8px; padding: 12px 14px; border-top: 1px solid var(--c-line); background: var(--c-surface); }
.editor-actions .el-input { max-width: 300px; }
.simulation-panel { padding-bottom: 14px; }
.simulation-panel > .field-label, .simulation-panel > .el-input, .simulation-panel > .el-button { margin: 9px 14px 0; width: calc(100% - 28px); }
.fact-inputs { display: grid; gap: 9px; padding: 12px 14px 0; }
.fact-field { display: grid; gap: 4px; font-size: 12px; }
.result-block { padding: 12px 14px 0; border-top: 1px solid var(--c-line); margin-top: 14px; }
.result-block h4 { margin: 0 0 8px; }
.result-block p { font-size: 12px; line-height: 1.5; overflow-wrap: anywhere; }
.result-block pre { max-height: 240px; overflow: auto; padding: 9px; background: var(--c-surface-2); font-family: var(--font-mono); font-size: 11px; white-space: pre-wrap; }
.difference-list { display: grid; gap: 8px; padding-left: 18px; font-size: 11px; }
.difference-list li { display: grid; gap: 3px; }
.publish-bar { position: sticky; bottom: 0; display: grid; grid-template-columns: minmax(220px, 1fr) minmax(200px, 260px) auto; gap: 10px; padding: 12px; margin-top: 14px; }
@media (max-width: 1200px) { .editor-columns { grid-template-columns: minmax(0, 1fr); } }
@media (max-width: 880px) { .rule-workspace { grid-template-columns: minmax(0, 1fr); } .rule-catalog { max-height: 340px; overflow: auto; } .row-fields { grid-template-columns: 1fr; } .publish-bar { grid-template-columns: 1fr; } }
</style>
