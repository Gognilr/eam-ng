<script setup lang="ts">
import { computed, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import { get as permitRead, type Model as PermitModel } from "@/modules/permit/permit";
import { inspection, type InspectionSchema as S } from "@/api/inspection";
import { formatDateTime } from "@/utils/date-time";
import GovernancePanel from "../components/GovernancePanel.vue";
import PreventionTools from "../components/PreventionTools.vue";
import AnomalyPhotos from "../components/AnomalyPhotos.vue";
import PhotoEvidence from "../components/PhotoEvidence.vue";
import ReferencePicker from "../components/ReferencePicker.vue";
import type { Choice } from "../references";
import { actionsInclude, useInspectionRead } from "../requests";
import { factoryTime, fieldWrite, readField } from "../field";

const route = useRoute();
const router = useRouter();
const mine = computed(() => route.name === "hazard.hazard.report");
const source = computed(() => mine.value && typeof route.query.source === "string" ? route.query.source : undefined);
const origin = useInspectionRead(() => source.value, inspection.anomaly);
const desk = useInspectionRead(() => mine.value ? "hazard/my-reports" : "hazard/hazards", readField<S["HazardDesk"]>);
const tools = useInspectionRead(() => "hazard/tools", readField<S["HazardTools"]>);
const people = ref<{ person: string; company?: string; behavior: string }[]>([]);
const rows = computed(() => desk.data.value?.reports?.filter(r => !route.params.id || r.id === route.params.id) ?? []);
const write = fieldWrite();
const text = ref("");
const code = ref("");
const location = ref(false);
const category = ref("");
const level = ref("");
const photos = ref<S["HazardPhoto"][]>([]);
const uploading = ref(false);
const notify = ref("");
const target = ref<S["HazardView"]>();
const action = ref("");
const reason = ref("");
const measures = ref("");
const temporary = ref<boolean>();
const due = ref("");
const person = ref<Choice>();
const unit = ref<Choice>();
const duplicate = ref("");
const stages: Record<string,string> = {
  PENDING_PLAN: "待制定治理方案", PLAN_APPROVAL: "治理方案审批中", RECTIFYING: "整改中",
  PENDING_ACCEPT: "待验收", PENDING_EVALUATION: "待评估", CLOSED: "已销号",
  DRAFT: "待补证或分派核实人", PENDING_VERIFY: "待核实", PENDING_RECTIFY: "待整改",
  PENDING_MAJOR_CONFIRM: "待重大确认", NOT_HAZARD: "不属于隐患", DUPLICATE: "重复上报",
};
const labels: Record<string,string> = { report: "补证并申请核实", verify: "核实定级", "reject-not-hazard": "退回并说明", "mark-duplicate": "标记重复" };
function reset() {
  target.value = undefined;
  text.value = code.value = level.value = category.value = duplicate.value = reason.value = measures.value = due.value = "";
  temporary.value = undefined;
  person.value = undefined;
  unit.value = undefined;
  photos.value = [];
  people.value = [];
  write.reset();
}
function saved(receipt: S["HazardReceipt"]) {
  notify.value = (receipt.no || "隐患原件") + " · " + (stages[receipt.status ?? ""] ?? "请刷新核对");
  reset();
  tools.refresh();
  desk.refresh();
  if (source.value || route.query.patrol) void router.replace("/hazard/my-reports");
}
async function fromPatrol() {
  const { permit, patrol } = route.query;
  if (!mine.value || source.value || typeof permit !== "string" || typeof patrol !== "string") return;
  const previous = text.value;
  try {
    const view = await permitRead<PermitModel["PermitView"]>("permits/"+encodeURIComponent(permit));
    const log = view.file?.history?.find(e => e.operation === patrol && e.action === "patrol" && e.result !== "PASS");
    if (!log || view.file?.id !== permit || !log.input?.note) throw new Error();
    if (route.query.permit !== permit || route.query.patrol !== patrol || text.value !== previous || target.value) return;
    text.value = "作业许可 " + view.file.number + " · 巡查 " + log.operation + "　" + log.input.note;
    notify.value = "已从巡查原件带入描述，请核对现场对象并补充照片。";
  } catch {
    notify.value = "无法核实巡查原件，请返回许可清单核实。";
  }
}
function report(draft: boolean) {
  if (source.value && (origin.data.value?.anomaly?.id !== source.value || !actionsInclude(origin.data.value,"to-hazard"))) return;
  if (!source.value && (!text.value || !code.value || (!draft && !photos.value.length))) return;
  void write.send<S["HazardReceipt"]>("hazard/hazards", {
    draft, photos: photos.value, categoryCode: category.value || undefined, suggestedLevel: level.value || undefined,
    ...(source.value ? { anomalyId: source.value, anomalyVersion: origin.data.value?.anomaly?.version } :
      { description: text.value, code: code.value, location: location.value }),
  },saved);
}
function select(row: S["HazardView"], name: string) {
  reset();
  target.value = row;
  action.value = name;
  level.value = row.suggestedLevel ?? "";
  category.value = row.categoryCode ?? "";
}
function decide() {
  const row = target.value;
  if (!row?.id || !actionsInclude(row,action.value)) return;
  void write.send<S["HazardReceipt"]>("hazard/hazards/" + row.id + "/actions/" + action.value, {
    version: row.version, photos: photos.value, categoryCode: category.value || undefined, levelCode: level.value || undefined,
    respOrgId: unit.value?.id, respPersonId: person.value?.id, dueAt: factoryTime(due.value),
    participants: action.value === "verify" && category.value === "BEHAVIOR" ? people.value : undefined,
    temporary: temporary.value, measures: measures.value, reason: reason.value, duplicateOf: duplicate.value || undefined,
  },saved);
}
</script>
<template>
  <main class="inspection-stack">
    <div class="inspection-line">
      <h1>{{ mine ? "随手拍与我的上报" : "隐患治理" }}</h1>
      <button
        :disabled="uploading || write.busy.value"
        @click="reset(); desk.refresh(); origin.refresh()"
      >
        刷新原件
      </button>
    </div>
    <p
      v-if="tools.failure.value"
      role="alert"
    >
      {{ tools.failure.value }}
    </p>
    <p v-if="mine">
      本年度累计积分 {{ tools.data.value?.personalPoints ?? "待核对" }}
    </p>
    <PreventionTools
      v-else-if="tools.data.value"
      :tools="tools.data.value"
      @refresh="tools.refresh(); desk.refresh()"
    />
    <p
      v-if="notify"
      role="status"
    >
      {{ notify }}
    </p>
    <p
      v-if="desk.failure.value || write.failure.value || origin.failure.value"
      role="alert"
    >
      {{ desk.failure.value || write.failure.value || origin.failure.value }}
    </p>
    <fieldset
      class="inspection-stack"
      :disabled="write.busy.value || write.conflict.value"
    >
      <form
        v-if="mine && !target && actionsInclude(desk.data.value,'report')"
        class="inspection-panel inspection-stack"
        @submit.prevent="report(false)"
      >
        <template v-if="source">
          <h2>巡检异常 {{ origin.data.value?.anomaly?.docNo }}</h2>
          <p>{{ origin.data.value?.anomaly?.description }} · 保留原实物、发现时间和原照片权限</p>
          <RouterLink to="/hazard/my-reports">
            取消转入
          </RouterLink>
        </template>
        <template v-else>
          <button
            v-if="route.query.permit && route.query.patrol"
            type="button"
            :disabled="!!text"
            @click="fromPatrol"
          >
            从许可巡查原件带入
          </button>
          <div class="inspection-line">
            <label><input
              v-model="location"
              type="checkbox"
            >按位置上报</label>
            <label>{{ location ? "现场位号" : "设备编码" }} <input
              v-model.trim="code"
              required
            ></label>
          </div>
          <label>现场情况 <textarea
            v-model.trim="text"
            maxlength="2000"
            required
          /></label>
        </template>
        <div class="inspection-line">
          <label>类别 <select v-model="category"><option value="">待核实</option><option
            v-for="opt in desk.data.value?.categories"
            :key="opt.code"
            :value="opt.code"
          >{{ opt.name }}</option></select></label>
          <label>建议级别 <select v-model="level"><option value="">待核实</option><option
            v-for="opt in desk.data.value?.levels"
            :key="opt.code"
            :value="opt.code"
          >{{ opt.name }}</option></select></label>
        </div>
        <AnomalyPhotos
          v-model="photos"
          v-model:uploading="uploading"
        />
        <div class="inspection-line">
          <button :disabled="uploading || (source ? !actionsInclude(origin.data.value,'to-hazard') : !photos.length)">
            实名上报
          </button>
          <button
            v-if="!source"
            type="button"
            :disabled="uploading"
            @click="report(true)"
          >
            保存草稿
          </button>
        </div>
      </form>
      <p v-if="!desk.busy.value && !rows.length">
        未查到有权查看的原件。
      </p>
      <section
        v-for="row in rows"
        :key="row.id"
        class="inspection-panel inspection-stack"
      >
        <h2>{{ row.no }} · {{ stages[row.status ?? ""] ?? "待核对" }}</h2>
        <p>发生 {{ formatDateTime(row.foundAt) }} · 接收 {{ formatDateTime(row.receivedAt) }} · 版本 {{ row.version }}</p>
        <p>{{ row.description }}</p>
        <p v-if="row.status === 'DRAFT'">
          {{ row.photoIds?.length ? "原件已保存，待有效规则分派核实人。" : "原件缺少照片，请补齐。" }}
        </p>
        <p v-if="row.reason">
          退回依据 · {{ row.reason }}
        </p>
        <p v-if="row.measures">
          {{ row.measures }} · 整改期限 {{ formatDateTime(row.dueAt) }}
        </p>
        <PhotoEvidence :file-ids="row.photoIds ?? []" />
        <RouterLink
          v-if="row.anomalyId && router.hasRoute('inspection.anomaly.detail')"
          :to="'/inspection/anomalies/' + row.anomalyId"
        >
          巡检原件与分支
        </RouterLink>
        <div class="inspection-line">
          <button
            v-for="a in row.availableActions?.filter(k => labels[k])"
            :key="a"
            :disabled="uploading"
            @click="select(row,a)"
          >
            {{ labels[a] }}
          </button>
        </div>
        <GovernancePanel
          v-if="!mine && row.id && tools.data.value"
          :key="row.id + '/' + row.version"
          :row="row"
          :tools="tools.data.value"
          :levels="desk.data.value?.levels ?? []"
          @saved="saved"
        />
        <form
          v-if="target && target.id === row.id"
          class="inspection-stack"
          @submit.prevent="decide"
        >
          <label v-if="action === 'reject-not-hazard'">退回原因 <textarea
            v-model.trim="reason"
            maxlength="500"
            required
          /></label>
          <label v-if="action === 'mark-duplicate'">并入原单 <select
            v-model="duplicate"
            required
          ><option
            v-for="other in desk.data.value?.reports?.filter(o => o.id !== row.id)"
            :key="other.id"
            :value="other.id"
          >{{ other.no }}</option></select></label>
          <AnomalyPhotos
            v-if="action === 'report'"
            v-model="photos"
            v-model:uploading="uploading"
          />
          <template v-if="action === 'verify'">
            <label>类别 <select
              v-model="category"
              required
            ><option
              v-for="opt in desk.data.value?.categories"
              :key="opt.code"
              :value="opt.code"
            >{{ opt.name }}</option></select></label>
            <label>级别 <select
              v-model="level"
              required
            ><option
              v-for="opt in desk.data.value?.levels"
              :key="opt.code"
              :value="opt.code"
            >{{ opt.name }}</option></select></label>
            <ReferencePicker
              kind="org"
              caption="责任单位"
              :selected="unit"
              @select="unit = $event; person = undefined"
            />
            <ReferencePicker
              v-if="unit"
              kind="person"
              caption="责任人"
              :parent-id="unit.id"
              :selected="person"
              @select="person = $event"
            />
            <fieldset v-if="category === 'BEHAVIOR'">
              <legend>涉及人员 · 外来人员按单位与人员配对记分，内部员工只登记</legend>
              <div
                v-for="(entry,index) in people"
                :key="index"
                class="inspection-line"
              >
                <label>人员编号<input
                  v-model.trim="entry.person"
                  required
                ></label>
                <label>外来单位编号（内部留空）<input
                  v-model.trim="entry.company"
                  @change="entry.company ||= undefined"
                ></label>
                <label>行为<select
                  v-model="entry.behavior"
                  required
                ><option
                  v-for="item in tools.data.value?.behaviors"
                  :key="item.code"
                  :value="item.code"
                >{{ item.name }}</option></select></label>
                <button
                  type="button"
                  @click="people.splice(index, 1)"
                >
                  移除
                </button>
              </div>
              <button
                type="button"
                @click="people.push({person:'', behavior:''})"
              >
                增加人员
              </button>
            </fieldset>
            <label>整改期限 <input
              v-model="due"
              type="datetime-local"
              required
            ></label>
            <label>整改措施 <textarea
              v-model.trim="measures"
              required
            /></label>
            <label>临时措施 <select
              v-model="temporary"
              required
            ><option :value="true">需要</option><option :value="false">不需要</option></select></label>
          </template>
          <div class="inspection-line">
            <button :disabled="uploading">
              确认{{ labels[action] }}
            </button><button
              type="button"
              :disabled="uploading"
              @click="reset"
            >
              取消
            </button>
          </div>
        </form>
      </section>
    </fieldset>
  </main>
</template>
