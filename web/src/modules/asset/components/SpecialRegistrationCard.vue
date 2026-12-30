<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from "vue";
import { client, unwrap } from "@/api/client";
import type { components } from "@/api/generated/schema";
import { localRegisteredRoute } from "@/app/router";
import { getAttrTemplate, listAttrTemplates, listDictionaries } from "@/api/attr";
import { parseAttributeDefinition, type AttributeDefinition } from "@/modules/attr/types";
import DynamicAttributeForm from "@/modules/attr/components/DynamicAttributeForm.vue";
import { getSpecialEquipmentRegistration } from "@/api/equipment-special-registration";
import { ApiError, errorMessage, httpStatus } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";

const props = defineProps<{ equipmentId: string; version?: number; kind?: string }>();
const emit = defineEmits<{ saved: [] }>();
type S = components["schemas"];
const original = shallowRef<S["SpecialRegistrationRef"]>();
const draft = ref<S["SpecialRegistrationSaveRequest"]>();
const dynamic = shallowRef<AttributeDefinition>();
const values = ref<Record<string, unknown>>({});
const dicts = shallowRef<S["DictionaryTypeView"][]>([]);
const fixed = {
  regCertNo: "使用登记证号", registerCode: "登记代码", deviceCode: "设备代码", internalNo: "单位内部编号",
  inspectionOrg: "检验机构", inspectionConclusion: "检验结论", safetyGrade: "安全等级",
};
const ready = ref(false);
async function edit() {
  if (!ready.value || loading.value || props.version == null || !allowed.value) return;
  const current = ++request;
  loading.value = true;
  failure.value = "";
  const row = original.value;
  const form: S["SpecialRegistrationSaveRequest"] = {
    version: props.version, regCertNo: row?.regCertNo, registerCode: row?.registerCode,
    deviceCode: row?.deviceCode, internalNo: row?.internalNo, inspectionOrg: row?.inspectionOrg,
    inspectionConclusion: row?.inspectionConclusion, safetyGrade: row?.safetyGrade,
    lastInspectionDate: row?.lastInspectionDate, inspectionCycleMonths: row?.inspectionCycleMonths,
    nextDateManual: row?.nextDateManual ?? false, nextInspectionDate: row?.nextInspectionDate,
    attrVersionId: row?.attrVersionId, attrs: row?.attrs,
  };
  try {
    dynamic.value = undefined;
    if (auth.can("sys:attr:view")) {
      const templates = (await listAttrTemplates()).filter(t => t.targetKind === "SE_REG" && t.enabled && t.currentVersionId);
      const template = templates.find(t => t.targetRef === props.kind) ?? templates.find(t => !t.targetRef);
      if (template?.id) {
        const detail = await getAttrTemplate(template.id);
        const source = detail.versions?.find(v => v.id === template.currentVersionId && v.status === "PUBLISHED");
        if (!source?.id || !source.definition || (row?.attrVersionId && row.attrVersionId !== source.id)) {
          throw new Error("登记模板已变更，请先核对原件版本。");
        }
        const dictionaries = await listDictionaries();
        if (current !== request) return;
        dicts.value = dictionaries;
        form.attrVersionId = source.id;
        // 受限引用与原附件只保留，避免把内部编号当作可编辑值。
        dynamic.value = { fields: parseAttributeDefinition(source.definition).fields.filter(f =>
          !f.type.startsWith("REF_") && f.type !== "FILE" && !f.multiple && !f.paired) };
      }
    }
    if (current !== request) return;
    values.value = { ...row?.attrs };
    draft.value = form;
  } catch (e) { if (current === request) failure.value = errorMessage(e); }
  finally { if (current === request) loading.value = false; }
}
async function save() {
  const form = draft.value;
  if (!form || !allowed.value || props.version !== form.version || loading.value) return;
  const id = props.equipmentId;
  const current = ++request;
  loading.value = true;
  failure.value = "";
  try {
    const body = {
      ...form, lastInspectionDate: form.lastInspectionDate || null,
      inspectionCycleMonths: typeof form.inspectionCycleMonths === "number" ? form.inspectionCycleMonths : null,
      nextInspectionDate: form.nextDateManual ? form.nextInspectionDate || null : null,
      attrs: form.attrVersionId ? values.value : undefined,
    };
    const saved = await client.PUT("/api/v1/asset/equipments/{id}/special-reg", {
      params: { path: { id } }, body,
    }).then(unwrap);
    if (current !== request) return;
    if (!saved.id || saved.equipmentId !== id || saved.version !== (original.value?.version ?? -1) + 1)
      throw new Error("登记回执与原件不符");
    reset();
    emit("saved");
  } catch (e) {
    if (current !== request) return;
    ready.value = false;
    draft.value = undefined;
    failure.value = errorMessage(e) + " 请刷新档案与登记，核对后再办理。";
  } finally { if (current === request) loading.value = false; }
}
const auth = useAuthStore();
const allowed = computed(() => auth.can("asset:equipment:edit"));
const requested = ref(false);
const loading = ref(false);
const failure = ref("");
const fields = shallowRef<{ label: string; value: string }[]>([]);
let request = 0;

function reset(): void {
  request++;
  original.value = draft.value = dynamic.value = undefined;
  values.value = {};
  dicts.value = [];
  ready.value = false;
  requested.value = false;
  loading.value = false;
  failure.value = "";
  fields.value = [];
}
watch([() => props.equipmentId, () => props.version, () => props.kind, () => auth.user], reset, { deep: true, flush: "sync" });
onBeforeUnmount(reset);

async function read(): Promise<void> {
  const id = props.equipmentId;
  if (!id || !allowed.value || loading.value) return;
  const current = ++request;
  requested.value = true;
  original.value = undefined;
  draft.value = undefined;
  ready.value = false;
  loading.value = true;
  failure.value = "";
  fields.value = [];
  try {
    const data = await getSpecialEquipmentRegistration(id);
    if (current !== request) return;
    if (!data.id || data.equipmentId !== id) throw new Error("登记数据与当前设备不符。");
    original.value = data;
    ready.value = true;
    const recorded: [string, string | number | undefined][] = [
      ["使用登记证号", data.regCertNo], ["登记代码", data.registerCode], ["设备代码", data.deviceCode],
      ["单位内部编号", data.internalNo], ["检验机构", data.inspectionOrg], ["上次检验日期", data.lastInspectionDate],
      ["检验结论（原记录）", data.inspectionConclusion], ["检验周期（月）", data.inspectionCycleMonths],
      ["下次检验日期", data.nextInspectionDate], ["安全等级", data.safetyGrade],
    ];
    fields.value = recorded.map(([label, value]) => ({ label, value: value == null || value === "" ? "未登记" : String(value) }));
    if (data.nextDateManual && data.nextInspectionDate) fields.value.push({ label: "下次日期来源", value: "人工登记" });
  } catch (error) {
    if (current === request) {
      ready.value = error instanceof ApiError && error.status === httpStatus.notFound;
      failure.value = error instanceof ApiError && [401, 403, 404].includes(error.status)
        ? "当前没有可读取的登记记录。" : errorMessage(error);
    }
  } finally {
    if (current === request) loading.value = false;
  }
}
</script>

<template>
  <section
    v-if="allowed"
    class="panel registration"
    aria-label="特种设备登记"
  >
    <header class="tool-heading">
      <div>
        <h2>特种设备登记</h2>
        <p class="page-note">
          仅显示当前实物登记，不是历史安装时的登记快照。
        </p>
      </div>
      <el-button
        :disabled="loading"
        :loading="loading"
        @click="read"
      >
        {{ requested ? "重新读取登记" : "读取特种设备登记" }}
      </el-button>
    </header>
    <p
      v-if="loading"
      role="status"
    >
      正在读取登记…
    </p>
    <p
      v-if="failure"
      class="tool-error"
      role="alert"
    >
      {{ failure }}
    </p>
    <p v-if="ready && version != null">
      设备版本 {{ version }} · 登记版本 {{ original?.version ?? '未取得' }}
      <el-button
        :disabled="loading"
        @click="edit"
      >
        {{ original ? '维护登记' : '新建登记' }}
      </el-button>
      <router-link
        v-if="localRegisteredRoute('/imports')"
        :to="{ path: '/imports', query: { definition: 'T09_SPECIAL_REGISTRATION' } }"
      >
        按原件批量登记
      </router-link>
    </p>
    <form
      v-if="draft"
      @submit.prevent="save"
    >
      <fieldset :disabled="loading">
        <legend>登记资料 · 原附件与引用保留</legend>
        <label
          v-for="(label, key) in fixed"
          :key="key"
        >{{ label }}<input v-model="draft[key]"></label>
        <label>上次检验<input
          v-model="draft.lastInspectionDate"
          type="date"
        ></label>
        <label>周期（月）<input
          v-model.number="draft.inspectionCycleMonths"
          type="number"
          min="1"
          step="1"
        ></label>
        <label><input
          v-model="draft.nextDateManual"
          type="checkbox"
        >手工指定下次日期</label>
        <label v-if="draft.nextDateManual">下次检验<input
          v-model="draft.nextInspectionDate"
          required
          type="date"
        ></label>
        <DynamicAttributeForm
          v-if="dynamic"
          v-model="values"
          :definition="dynamic"
          :dictionaries="dicts"
        />
        <button type="submit">
          按设备原版保存登记
        </button>
        <button
          type="button"
          @click="draft = undefined"
        >
          取消
        </button>
      </fieldset>
    </form>
    <dl
      v-if="fields.length"
      class="tool-summary"
    >
      <div
        v-for="field in fields"
        :key="field.label"
      >
        <dt>{{ field.label }}</dt><dd>{{ field.value }}</dd>
      </div>
    </dl>
  </section>
</template>

<style scoped>
fieldset { display: flex; flex-wrap: wrap; align-items: end; gap: 12px; border: 1px solid var(--c-line); }
label { display: grid; gap: 4px; }
input, button { padding: 7px; }
.registration { padding: 16px 18px; min-width: 0; overflow-wrap: anywhere; }
h2 { margin: 0; font-size: 16px; }
.tool-summary > div { min-width: 0; }
</style>
