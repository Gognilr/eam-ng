<script setup lang="ts">
import { computed, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import type { InspectionSchema as S } from "@/api/inspection";
import { formatDateTime } from "@/utils/date-time";
import PhotoEvidence from "../components/PhotoEvidence.vue";
import ReferencePicker from "../components/ReferencePicker.vue";
import AnomalyPhotos from "../components/AnomalyPhotos.vue";
import type { Choice } from "../references";
import { actionsInclude, useInspectionRead } from "../requests";
import { readField, fieldWrite, factoryTime } from "../field";

const route = useRoute();
const progressOnly = computed(() => route.name === "inspection.special.progress");
const router = useRouter();
const desk = useInspectionRead(() => "inspection/special-checks", readField<S["InspectionDesk"]>);
const write = fieldWrite();
const owner = ref<Choice>();
const name = ref("");
const lines = ref("");
const template = ref<S["SpecialTemplate"]>();
const kind = ref("UNIT");
const scope = ref<Choice>();
const checkpoint = ref<Choice>();
const units = ref<Choice[]>([]);
const due = ref("");
const selected = ref<S["SpecialTask"]>();
const seq = ref(0);
const result = ref("OK");
const level = ref("WARN");
const code = ref("");
const notes = ref("");
const photos = ref<S["AnomalyPhoto"][]>([]);
const uploading = ref(false);
const at = ref("");
let captureTime: string | undefined;
const choice = computed(() => selected.value?.items?.[seq.value - 1]);
const notice = ref("");
function refresh() {
  selected.value = undefined;
  template.value = undefined;
  photos.value = [];
  write.reset();
  desk.refresh();
}
function saved() {
  notice.value = "已收到保存回执。";
  refresh();
}
function create() {
  const items = lines.value.split(/\r?\n/).map(s => s.trim()).filter(Boolean);
  if (!owner.value || !items.length) return;
  void write.send("inspection/special-templates", { name: name.value, ownerOrgId: owner.value.id, items }, () => {
    name.value = lines.value = "";
    saved();
  });
}
function issue() {
  if (!scope.value || !units.value.length || !template.value?.id) return;
  void write.send("inspection/special-templates/" + template.value.id + "/actions/issue", {
    scopeKind: kind.value, scopeId: scope.value.id, organizations: units.value.map(x => x.id),
    dueAt: factoryTime(due.value), checkpointId: checkpoint.value?.id, checkpointVersion: checkpoint.value?.version,
  }, saved);
}
function choose(task: S["SpecialTask"], index: number) {
  selected.value = task;
  seq.value = index;
  notes.value = code.value = "";
  photos.value = [];
  at.value = "";
  captureTime = undefined;
  result.value = "OK";
}
function record() {
  const task = selected.value;
  if (!task?.id || !choice.value || uploading.value) return;
  captureTime ??= new Date().toISOString();
  void write.send("inspection/special-subtasks/" + task.id + "/actions/record", {
    version: task.version, seq: seq.value, result: result.value, note: notes.value, photos: photos.value,
    occurredAt: factoryTime(at.value) ?? captureTime, equipmentCode: code.value || undefined, ...(result.value === "ISSUE" ? { severity: level.value } : {}),
  }, saved);
}
function resolved(task: S["SpecialTask"]) {
  const issues = task.results?.filter(r => r.result === "ISSUE") ?? [];
  if (!issues.length) return "无问题";
  if (!issues.every(r => !!r.anomalyStatus)) return "待核对";
  const done = issues.filter(r => r.anomalyStatus === "ELIMINATED" || r.anomalyStatus === "CLOSED").length;
  return done + " / " + issues.length + "（" + Math.round(100 * done / issues.length) + "%）";
}
</script>

<template>
  <main class="inspection-stack">
    <div class="inspection-line">
      <h1>{{ progressOnly ? "专项进度" : "专项检查" }}</h1><button
        type="button"
        @click="refresh"
      >
        刷新原件
      </button>
    </div>
    <p
      v-if="desk.failure.value || write.failure.value"
      role="alert"
    >
      {{ desk.failure.value || write.failure.value }}
    </p>
    <p
      v-if="notice"
      role="status"
    >
      {{ notice }}
    </p>
    <fieldset
      v-if="desk.data.value"
      class="inspection-stack"
      :disabled="write.busy.value || write.conflict.value"
    >
      <form
        v-if="!progressOnly && actionsInclude(desk.data.value, 'template')"
        class="inspection-panel inspection-stack"
        @submit.prevent="create"
      >
        <h2>新建可复用模板</h2>
        <ReferencePicker
          kind="org"
          caption="发起单位"
          :selected="owner"
          @select="owner = $event"
        />
        <label>名称 <input
          v-model.trim="name"
          required
          maxlength="100"
        ></label>
        <label>检查内容，每行一项 <textarea
          v-model="lines"
          required
          rows="4"
        /></label>
        <button :disabled="!owner">
          保存模板
        </button>
      </form>
      <details
        v-for="t in progressOnly ? [] : desk.data.value.templates"
        :key="t.id"
        class="inspection-panel"
      >
        <summary>{{ t.name }} · {{ t.items?.length }} 项</summary>
        <ol>
          <li
            v-for="(line, i) in t.items"
            :key="i"
          >
            {{ line }}
          </li>
        </ol>
        <button
          v-if="actionsInclude(t, 'issue')"
          @click="template = t"
        >
          选择范围并下发
        </button>
      </details>
      <form
        v-if="template"
        class="inspection-panel inspection-stack"
        @submit.prevent="issue"
      >
        <h2>{{ template.name }} · 下发</h2>
        <label>检查范围 <select
          v-model="kind"
          @change="scope = undefined"
        ><option value="UNIT">装置</option><option value="AREA">区域</option><option value="CLASS">设备子类</option></select></label>
        <ReferencePicker
          :key="kind"
          :kind="kind === 'CLASS' ? 'class' : kind === 'UNIT' ? 'unit' : 'area'"
          caption="检查对象"
          :selected="scope"
          @select="scope = $event"
        />
        <ReferencePicker
          kind="org"
          caption="责任单位"
          add
          @select="unit => { if (!units.some(x => x.id === unit.id)) units.push(unit); }"
        />
        <div class="inspection-line">
          <button
            v-for="unit in units"
            :key="unit.id"
            type="button"
            @click="units = units.filter(x => x.id !== unit.id)"
          >
            {{ unit.label }} · 移除
          </button>
        </div>
        <ReferencePicker
          kind="checkpoint"
          caption="强制 NFC 点位（可选，须用终端执行）"
          :selected="checkpoint"
          clearable
          @select="checkpoint = $event"
          @clear="checkpoint = undefined"
        />
        <label>截止时间（工厂）<input
          v-model="due"
          required
          type="datetime-local"
        ></label>
        <button :disabled="!units.length || !scope">
          按 {{ units.length }} 个责任单位下发
        </button>
      </form>
      <article
        v-for="task in desk.data.value.tasks?.filter(row => !route.params.id || row.id === route.params.id)"
        :key="task.id"
        class="inspection-panel"
      >
        <h2>{{ task.name }} · {{ task.orgName }}</h2>
        <p>
          截止 {{ formatDateTime(task.dueAt) }} · 完成 {{ task.results?.length }} / {{ task.items?.length }}
          （{{ Math.round(100 * (task.results?.length ?? 0) / (task.items?.length || 1)) }}%） · 已消除或现场关闭的问题 {{ resolved(task) }}
          {{ task.closed ? " · 已结束" : "" }}
        </p>
        <p v-if="task.checkpoint">
          到 {{ task.checkpoint }} 使用防爆终端刷卡
        </p>
        <ol>
          <li
            v-for="(line, i) in task.items"
            :key="i"
          >
            {{ line }}
            <span
              v-for="row in task.results?.filter(r => r.seq === i+1)"
              :key="row.id"
            >
              · {{ row.result === 'ISSUE' ? "发现问题" : row.result === 'OK' ? "正常" : "不适用" }} {{ row.note }}
              · {{ formatDateTime(row.occurredAt) }} · 照片 {{ row.photos?.length }}
              <PhotoEvidence
                v-if="row.photos?.length"
                :file-ids="row.photos"
              />
              <RouterLink
                v-if="row.anomalyId && router.hasRoute('inspection.anomaly.detail')"
                :to="'/inspection/anomalies/' + row.anomalyId"
              >查看问题与分支</RouterLink>
            </span>
            <button
              v-if="!progressOnly && actionsInclude(task,'record') && !task.results?.some(r => r.seq === i+1)"
              :disabled="uploading"
              @click="choose(task,i+1)"
            >
              记录
            </button>
          </li>
        </ol>
        <button
          v-if="!progressOnly && actionsInclude(task,'close')"
          @click="write.send('inspection/special-checks/'+task.checkId+'/actions/close?version='+task.checkVersion,{},saved)"
        >
          结束本次专项检查
        </button>
        <form
          v-if="selected?.id === task.id"
          class="inspection-stack"
          @submit.prevent="record"
        >
          <h3>{{ choice }}</h3>
          <label>检查时间（留空取提交时刻） <input
            v-model="at"
            type="datetime-local"
            step="1"
          ></label>
          <label>结果 <select v-model="result"><option value="OK">正常</option><option value="ISSUE">发现问题</option><option value="NA">不适用</option></select></label>
          <label>设备编码（年度自检必填）<input
            v-model.trim="code"
            :required="result === 'ISSUE'"
          ></label>
          <template v-if="result === 'ISSUE'">
            <label>异常级别 <select v-model="level"><option value="WARN">预警</option><option value="ALARM">报警</option><option value="URGENT">紧急</option></select></label>
          </template>
          <label>说明 <textarea
            v-model.trim="notes"
            :required="result === 'ISSUE'"
          /></label>
          <AnomalyPhotos
            v-model="photos"
            v-model:uploading="uploading"
          />
          <button :disabled="uploading">
            保存原件
          </button>
        </form>
      </article>
    </fieldset>
  </main>
</template>
