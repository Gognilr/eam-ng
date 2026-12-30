<script setup lang="ts">
import { requireImportWorkbook } from "@/modules/imports/workbook-download";
import { computed, onScopeDispose, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import { rawRequest, downloadFile } from "@/api/client";
import { errorMessage } from "@/api/problem";
import type { InspectionSchema as S } from "@/api/inspection";
import { formatDateTime } from "@/utils/date-time";
import CareTrend from "../components/CareTrend.vue";
import PhotoEvidence from "../components/PhotoEvidence.vue";
import ReferencePicker from "../components/ReferencePicker.vue";
import AnomalyPhotos from "../components/AnomalyPhotos.vue";
import { actionsInclude, useInspectionRead } from "../requests";
import { readField, fieldWrite, factoryTime } from "../field";

const route = useRoute();
const router = useRouter();
const desk = useInspectionRead(() => "inspection/care-units", readField<S["InspectionDesk"]>);
const write = fieldWrite();
const roles: Record<string, string> = { MECH: "机械", ELEC: "电气", INST: "仪表", OPER: "操作", MGMT: "管理" };
const team = ref<(S["CareMember"] & { label?: string })[]>([]);
const code = ref("");
const revision = ref<number>();
const current = ref<S["CareUnit"]>();
const layer = ref("CARE");
const at = ref("");
const rows = ref<{ item: S["CheckDefinition"]; point?: string; input: S["CareValue"]; uploading: boolean }[]>([]);
const notice = ref("");
const errors = ref<string[]>([]);
const importing = ref(false);
let fileRead: AbortController | undefined;
onScopeDispose(() => fileRead?.abort());
const blocked = computed(() => importing.value || rows.value.some(r => r.uploading) || write.busy.value);
function refresh() {
  current.value = undefined;
  rows.value = [];
  team.value = [];
  revision.value = undefined;
  code.value = "";
  write.reset();
  desk.refresh();
}
function saveTeam() {
  void write.send("inspection/care-units", {
    equipmentCode: code.value, version: revision.value, team: team.value.map(({ role, personId }) => ({ role, personId })),
  }, () => { notice.value = "小组已更新"; refresh(); });
}
function edit(unit: S["CareUnit"]) {
  team.value = [...(unit.team ?? [])];
  revision.value = unit.version;
  code.value = unit.equipment?.equipCode ?? "";
}
function start(unit: S["CareUnit"], kind: string) {
  current.value = unit;
  layer.value = kind;
  at.value = formatDateTime(new Date().toISOString()).replace(" ", "T");
  errors.value = [];
  rows.value = [];
  for (const entry of unit.items ?? []) {
    if (!entry.id || entry.version === undefined || entry.item?.layer !== kind) continue;
    const item = entry.item;
    for (const p of item.points?.length ? item.points : [undefined]) {
      rows.value.push({ item, point: p?.name, uploading: false,
        input: { itemId: entry.id, version: entry.version, pointCode: p?.code, photos: [] } });
    }
  }
}
async function downloadTemplate() {
  if (blocked.value) return;
  const controller = new AbortController();
  fileRead = controller;
  importing.value = true;
  try {
    await downloadFile("/api/v1/inspection/care-records/template", "INSP_CARE_XLS.xlsx", {
      signal: controller.signal, stillCurrent: () => fileRead === controller && !controller.signal.aborted,
      validate: requireImportWorkbook,
    });
  } catch (reason) { if (!controller.signal.aborted) errors.value = [errorMessage(reason)]; }
  finally { importing.value = false; }
}
async function preview(event: Event) {
  const input = event.target as HTMLInputElement;
  const file = input.files?.[0];
  input.value = "";
  if (!file || !current.value?.id) return;
  const controller = new AbortController();
  fileRead = controller;
  importing.value = true;
  errors.value = [];
  try {
    const records = await rawRequest<S["CareImportRow"][]>("/api/v1/inspection/care-units/" + current.value.id + "/actions/preview", {
      method: "POST", body: file, signal: controller.signal, headers: { "Content-Type": "application/octet-stream" },
    });
    if (controller.signal.aborted) return;
    errors.value = records.filter(r => r.error).map(r => (r.row ? "第 " + r.row + " 行 " : "") + r.refTag + " · " + r.error);
    const byTag = new Map(records.map(r => [r.refTag, r.value]));
    if (errors.value.length) return;
    if (rows.value.length !== byTag.size || rows.value.some(r => !r.item.refTag || !byTag.has(r.item.refTag))) {
      errors.value = ["参数表与导入列不一致，请重新读取机组。"];
      return;
    }
    for (const row of rows.value) row.input.value = byTag.get(row.item.refTag ?? "");
    notice.value = "读数已带入。请核对采集时间与单位后保存。";
  } catch (reason) { errors.value = [errorMessage(reason)]; }
  finally { importing.value = false; }
}
function submit() {
  if (blocked.value || !current.value?.id) return;
  void write.send("inspection/care-units/" + current.value.id + "/actions/record", {
    version: current.value.version, equipmentVersion: current.value.equipment?.version,
    layer: layer.value, occurredAt: factoryTime(at.value), values: rows.value.map(row => row.input),
  }, () => { notice.value = "已登记整组记录。"; refresh(); });
}
</script>

<template>
  <main class="inspection-stack">
    <div class="inspection-line">
      <h1>特护机组</h1><button
        :disabled="blocked"
        @click="refresh"
      >
        刷新档案
      </button>
    </div>
    <p
      v-if="notice"
      role="status"
    >
      {{ notice }}
    </p>
    <p
      v-if="desk.failure.value || write.failure.value"
      role="alert"
    >
      {{ desk.failure.value || write.failure.value }}
    </p>
    <form
      v-if="actionsInclude(desk.data.value,'team')"
      class="inspection-panel inspection-stack"
      @submit.prevent="saveTeam"
    >
      <h2>五方小组</h2>
      <label>实物编码 <input
        v-model.trim="code"
        required
        :readonly="revision !== undefined"
      ></label>
      <div
        v-for="(title, role) in roles"
        :key="role"
        class="inspection-line"
      >
        <ReferencePicker
          kind="person"
          :caption="title"
          add
          @select="p => team.push({ personId: p.id, role: String(role), label: p.label })"
        />
        <button
          v-for="member in team.filter(m => m.role === role)"
          :key="member.personId"
          type="button"
          @click="team = team.filter(m => m !== member)"
        >
          {{ member.label ?? member.personId }} · 移除
        </button>
      </div>
      <button :disabled="blocked || !Object.keys(roles).every(role => team.some(m => m.role === role))">
        保存小组
      </button>
    </form>
    <p v-if="desk.data.value && !desk.data.value.units?.length">
      当前没有可见机组
    </p>
    <article
      v-for="unit in desk.data.value?.units?.filter(row => !route.params.id || row.id === route.params.id)"
      :key="unit.id"
      class="inspection-panel inspection-stack"
    >
      <h2>{{ unit.equipment?.equipCode }} · {{ unit.equipment?.name }} {{ unit.equipment?.tagNo }}</h2>
      <div class="inspection-line">
        <button
          v-if="actionsInclude(unit,'team')"
          @click="edit(unit)"
        >
          编辑小组
        </button>
        <button
          v-if="actionsInclude(unit,'CARE')"
          :disabled="blocked"
          @click="start(unit,'CARE')"
        >
          操作记录
        </button>
        <button
          v-if="actionsInclude(unit,'CARE_JOINT')"
          :disabled="blocked"
          @click="start(unit,'CARE_JOINT')"
        >
          联合检查
        </button>
      </div>
      <form
        v-if="current?.id === unit.id"
        class="inspection-stack"
        @submit.prevent="submit"
      >
        <div class="inspection-line">
          <label>采集时间（工厂） <input
            v-model="at"
            required
            type="datetime-local"
            step="1"
          ></label>
          <template v-if="layer === 'CARE'">
            <button
              type="button"
              :disabled="blocked"
              @click="downloadTemplate"
            >
              下载 Excel 模板
            </button>
            <label>按参考位号导入 <input
              type="file"
              accept=".xlsx"
              :disabled="blocked"
              @change="preview"
            ></label>
          </template>
        </div>
        <p
          v-for="message in errors"
          :key="message"
          role="alert"
        >
          {{ message }}
        </p>
        <div class="parameter-grid">
          <div
            v-for="(row,index) in rows"
            :key="layer + index"
          >
            <label>{{ row.item.name }} {{ row.point }} · {{ row.item.refTag }} {{ row.item.unitCode }}
              <select
                v-if="row.item.itemType === 'OBSERVE'"
                v-model="row.input.value"
                required
              >
                <option value="NORMAL">正常</option>
                <option
                  v-for="opt in unit.options?.phenomena?.filter(o => !row.item.phenomena?.length || row.item.phenomena.some(p => p.code === o.code))"
                  :key="opt.code"
                  :value="opt.code"
                >{{ opt.name }}</option>
              </select>
              <input
                v-else-if="row.item.itemType !== 'PHOTO'"
                v-model.trim="row.input.value"
                required
                :inputmode="row.item.itemType === 'TEXT' ? 'text' : 'decimal'"
              >
            </label>
            <small v-if="row.item.itemType === 'MEASURE'">预警 {{ row.item.warnLow ?? "—" }} ～ {{ row.item.warnHigh ?? "—" }} · 报警 {{ row.item.alarmLow ?? "—" }} ～ {{ row.item.alarmHigh ?? "—" }}</small>
            <details v-if="row.item.photoRule !== 'NEVER' || row.item.itemType === 'PHOTO'">
              <summary>现场照片（{{ row.input.photos.length }}）</summary>
              <AnomalyPhotos
                v-model="row.input.photos"
                v-model:uploading="row.uploading"
              />
            </details>
          </div>
        </div>
        <button :disabled="blocked || !!errors.length">
          核对并保存 {{ rows.length }} 项
        </button>
      </form>
      <details
        v-for="batch in unit.history"
        :key="batch.id"
        :open="!!batch.id && route.query.batch === batch.id"
      >
        <summary>{{ formatDateTime(batch.occurredAt) }} · {{ batch.layer === 'CARE' ? "操作记录" : "联合检查" }} · {{ batch.readings?.length }} 项</summary>
        <p>接收 {{ formatDateTime(batch.receivedAt) }} · 记录人 {{ batch.personId }}</p>
        <div
          v-for="(row,index) in batch.readings"
          :key="index"
        >
          {{ row.original?.item?.name }} {{ row.reading?.pointCode }} · {{ row.reading?.value }} {{ row.original?.item?.unitCode }} · {{ row.level }}
          <PhotoEvidence
            v-if="row.reading?.photos?.length"
            :file-ids="row.reading.photos.map(p => p.fileId)"
          />
          <RouterLink
            v-if="row.anomalyId && router.hasRoute('inspection.anomaly.detail')"
            :to="'/inspection/anomalies/' + row.anomalyId"
          >
            异常与关联工单
          </RouterLink>
          <details v-if="row.original?.item?.itemType === 'MEASURE'">
            <summary>同版跨班趋势</summary>
            <CareTrend
              :unit="unit"
              :row="row"
            />
          </details>
        </div>
      </details>
    </article>
  </main>
</template>

<style scoped>
.parameter-grid { display: grid; grid-template-columns: repeat(auto-fit,minmax(240px,1fr)); gap: 12px; }
.parameter-grid label { display: grid; gap: 4px; }
</style>
