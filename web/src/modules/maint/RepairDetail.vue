<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import ExecutionPanel from "./ExecutionPanel.vue";
import CaseSuggestions from "./CaseSuggestions.vue";
import { client, unwrap } from "@/api/client";
import { formatDateTime } from "@/utils/date-time";
import { useInspectionRead, useInspectionWrite, validVersion } from "../inspection/requests";
import { detailRoute, formatState, labels, type Schema } from "./desk";

const props = defineProps<{ id: string }>();
const route = useRoute();
const router = useRouter();
const dispatchPage = route.name === "maint.dispatch.form";
const { data, busy, failure, refresh } = useInspectionRead(() => props.id, async (id, signal) => {
  const result = await client.GET("/api/v1/maint/desk/{id}", { signal, params: { path: { id } } }).then(unwrap);
  if (result.order?.id !== id || !validVersion(result.order.version)) throw new Error("工单与原件不符，请重新查询。");
  return result;
});
const source = useInspectionRead(() => data.value?.order?.id && props.id + "/" + data.value.order.version,
  (_, signal) => client.GET("/api/v1/pm/work-orders/{id}", { signal, params: { path: { id: props.id } } }).then(unwrap));
const work = computed(() => data.value?.order);
const actions = computed(() => data.value?.availableActions ?? []);
const op = ref("");
const reason = ref("");
const mode = ref("");
const amount = ref<number | string>("");
const hours = ref<number | string>("");
const shutdown = ref("");
const unit = ref("");
const company = ref("");
const search = ref("");
const photo = ref<string>();
const message = ref("");
const write = useInspectionWrite();
const image = useInspectionRead(() => photo.value, (fileId, signal) =>
  client.GET("/api/v1/maint/desk/{id}/photos/{fileId}", { signal, params: { path: { id: props.id, fileId } } }).then(unwrap));
const materials = useInspectionRead(() => op.value === "materials" ? search.value : undefined, (keyword, signal) =>
  client.GET("/api/v1/maint/desk/{id}/materials", { signal, params: { path: { id: props.id }, query: { keyword } } }).then(unwrap));
const dispatch = computed(() => ["dispatch", "reassign"].includes(op.value));
const assessment = computed(() => ["confirm-repair", "evaluate", "to-backlog"].includes(op.value));
const needReason = computed(() => ["return", "reject", "continue-evaluation", "to-project", "to-backlog", "cancel", "refuse", "reassign"].includes(op.value));
const territory = computed(() => ["territory-confirm", "confirm-shutdown"].includes(op.value));
const back = computed(() => ({
  name: route.query.mine === "1" ? "maint.work-order.mine" : "maint.work-order.list", query: route.query,
}));
function choose(action: string) {
  if (!dispatchPage && ["dispatch", "reassign"].includes(action)) {
    void router.push({ name: "maint.dispatch.form", params: { id: props.id }, query: route.query });
    return;
  }
  op.value = action;
  reason.value = action === "describe" ? work.value?.symptom ?? "" : "";
  mode.value = action === "confirm-repair" ? "SELF" : "";
  shutdown.value = amount.value = hours.value = "";
  unit.value = data.value?.recommendedOrgId ?? "";
  company.value = data.value?.recommendedCompanyId ?? "";
}
watch(data, () => {
  photo.value = undefined;
  choose(dispatchPage ? actions.value.find(x => ["dispatch", "reassign"].includes(x)) ?? "" : "");
});
function reread() {
  write.reset();
  refresh();
}
function submit() {
  const action = op.value;
  const version = work.value?.version;
  if (!validVersion(version) || !actions.value.includes(action) || action === "materials") return;
  const body: Schema["WorkCommand"] = { version };
  if (needReason.value) {
    if (!reason.value.trim()) return;
    body.reason = reason.value.trim();
  }
  if (action === "describe") body.symptom = reason.value.trim();
  if (assessment.value) {
    if (amount.value === "" || !mode.value || Number(amount.value) < 0) return;
    body.repairMode = mode.value;
    body.estCostTotal = Number(amount.value);
    if (action === "evaluate" || action === "to-backlog") body.estimatedHours = Number(hours.value);
  }
  if (territory.value) {
    if (!shutdown.value) return;
    body.needShutdown = shutdown.value === "yes";
  }
  if (dispatch.value) {
    if (work.value?.repairMode === "OUTSOURCE") {
      const chosen = data.value?.companies?.find(c => c.id === company.value);
      if (!chosen?.linkedOrgId) return;
      body.execOrgId = chosen.linkedOrgId;
      body.execContractorId = chosen.id;
    } else body.execOrgId = unit.value;
  }
  const id = props.id;
  void write.submit({ id, action, body }, (key, signal) =>
    client.POST("/api/v1/maint/desk/{id}/actions/{action}", {
      signal, params: { path: { id, action }, header: { "Idempotency-Key": key } }, body,
    }).then(unwrap), (receipt) => {
    message.value = receipt.replayed ? "已核对原回执，请查看现状。" : "已收到办理回执。";
    if (action === "refuse" || action === "return") void router.replace(back.value);
    else if (dispatchPage) void router.replace({ ...detailRoute(id), query: route.query });
    else reread();
  });
}
</script>

<template>
  <section class="inspection-panel">
    <nav class="inspection-line">
      <RouterLink :to="back">
        返回台账
      </RouterLink>
      <RouterLink
        v-if="dispatchPage"
        :to="{ ...detailRoute(id), query: route.query }"
      >
        返回工单
      </RouterLink>
      <RouterLink
        v-if="data?.anomalyId && router.hasRoute('inspection.anomaly.detail')"
        :to="{ name: 'inspection.anomaly.detail', params: { id: data.anomalyId } }"
      >
        查原异常、读数和照片
      </RouterLink>
      <RouterLink
        v-if="work?.status === 'PENDING_APPROVAL' && router.hasRoute('approval-todo')"
        :to="{ name: 'approval-todo' }"
      >
        打开我的审批待办
      </RouterLink>
      <button
        :disabled="busy || write.busy.value"
        @click="reread"
      >
        重读原单
      </button>
    </nav>
    <p
      v-if="failure || write.failure.value"
      role="alert"
    >
      {{ failure || write.failure.value }}
    </p>
    <p
      v-if="message"
      role="status"
    >
      {{ message }}
    </p>
    <template v-if="data && work && !write.missing.value">
      <h1>{{ dispatchPage ? "派工 · " : "" }}{{ work.docNo }}　{{ formatState(work.status) }}</h1>
      <div class="inspection-line">
        <strong>{{ work.equipmentCode }} / {{ work.tagNo }}</strong>
        <span>{{ data.type === "PROJECT" ? "工程施工" : data.type === "SMALL_WORKS" ? "零星工程" : data.type === "PM" ? "预防维护" : data.type === "PLANNED" ? "计划检修" : data.type === "EMERGENCY" ? "事故抢修" : "故障报修" }} · {{ data.priority }}</span>
        <span>发生于 {{ formatDateTime(work.occurredAt) }}</span><span>第 {{ work.version }} 版</span>
      </div>
      <p class="wrap">
        {{ work.symptom }}
      </p>
      <RouterLink
        v-if="router.hasRoute('project.project.list') && (work.status==='CONVERTED' || data.source==='PROJECT')"
        :to="{path:'/project/projects',query:{order:work.id}}"
      >
        查承接项目
      </RouterLink>
      <RouterLink
        v-if="router.hasRoute('maint.permit.list')"
        :to="{path:'/maint/permits',query:{order:work.id}}"
      >
        作业许可与原票核实
      </RouterLink>
      <RouterLink
        v-if="router.hasRoute('specialty.energy.list')"
        :to="{path:'/specialty/energy',query:{order:work.id}}"
      >
        停送电与专业联系单
      </RouterLink>
      <RouterLink
        v-if="source.data.value?.backlog"
        :to="'/pm/backlog/' + source.data.value.backlog"
      >
        查看停机待办
      </RouterLink>
      <article
        v-for="task in source.data.value?.maintenance?.tasks"
        :key="task.source"
      >
        <h3>{{ task.title }} · {{ task.hours }} 工时 · 预估 {{ task.cost }} 元</h3>
        <RouterLink
          v-if="task.procedure"
          :to="'/pm/proc/' + task.procedure"
        >
          查引用规程原版
        </RouterLink>
        <p v-if="task.permits?.length">
          作业票需求　{{ task.permits.join("、") }}
        </p>
        <ol>
          <li
            v-for="step in task.steps"
            :key="step.id"
          >
            {{ step.acceptance ? "验收" : step.section }} · {{ step.text }}
            {{ step.standard }} {{ step.control }} {{ step.measured ? "需实测" : "" }} {{ step.lower }} {{ step.upper }}
          </li>
        </ol>
        <p
          v-for="part in task.parts"
          :key="part.code"
        >
          {{ part.code }} · {{ part.name }}　{{ part.quantity }} {{ part.unit }}
        </p>
      </article>
      <div
        v-if="data.reportPhotos?.length"
        class="inspection-line"
      >
        <button
          v-for="(p, index) in data.reportPhotos"
          :key="p"
          @click="photo = p"
        >
          报修照片 {{ index + 1 }}
        </button>
        <img
          v-if="image.data.value?.base64 && /^image\/(jpeg|png|webp)$/.test(image.data.value.mimeType ?? '')"
          :src="'data:' + image.data.value.mimeType + ';base64,' + image.data.value.base64"
          alt="报修现场缩略图"
        >
        <span
          v-if="image.failure.value"
          role="alert"
        >{{ image.failure.value }}</span>
      </div>
      <p>
        维修方式 {{ work.repairMode === "SELF" ? "自修" : work.repairMode === "OUTSOURCE" ? "委外" : "待确认" }}　
        预估费用 {{ work.estCostTotal ?? "待确认" }}　停机 {{ work.needShutdown == null ? "待确认" : work.needShutdown ? "需要" : "无需" }}
      </p>
      <p>
        执行单位 {{ data.unit ?? "待派" }}　响应截止 {{ formatDateTime(work.responseDueAt) }}　
        接单 {{ formatDateTime(data.takenAt) }}　完成截止 {{ formatDateTime(work.finishDueAt) }}
      </p>
      <CaseSuggestions
        v-if="actions.includes('evaluate')"
        :order-id="id"
      />
      <RouterLink
        v-if="work.status === 'CLOSED' && router.hasRoute('maint.failure.source')"
        :to="{ name: 'maint.failure.source', params: { orderId: id } }"
      >
        查本单故障案例
      </RouterLink>
      <p v-if="data.notice">
        {{ data.notice }}
      </p>
      <ExecutionPanel
        v-if="!dispatchPage && work.id && validVersion(work.version) && (data.takenAt || work.status === 'CLOSED')"
        :id="work.id"
        :key="work.id + '/' + work.version"
        :version="work.version"
        @changed="reread"
      />
      <div
        v-if="!dispatchPage"
        class="inspection-line"
      >
        <button
          v-for="action in actions"
          :key="action"
          :disabled="write.busy.value || write.conflict.value"
          @click="choose(action)"
        >
          {{ labels[action] ?? action }}
        </button>
      </div>
      <p v-else-if="!dispatch">
        当前无派工或改派动作，请核对最新状态及权限。
      </p>
      <section v-if="op === 'materials'">
        <label>按物料名称查机旁库 <input
          v-model="search"
          type="search"
        ></label>
        <p
          v-if="materials.failure.value"
          role="alert"
        >
          {{ materials.failure.value }}
        </p>
        <p
          v-for="(item, index) in materials.data.value"
          :key="index"
        >
          {{ item.store }} · {{ item.item }} · {{ item.quantity }} {{ item.unit }}
        </p>
        <p>仅列有权机旁记录。其他来源待接，缺数不作零。</p>
      </section>
      <form
        v-else-if="op"
        @submit.prevent="submit"
      >
        <fieldset
          :disabled="write.busy.value || write.conflict.value"
          class="inspection-stack"
        >
          <legend>{{ labels[op] }}</legend>
          <label v-if="op === 'describe' || needReason">{{ needReason ? "原因" : "现场现象" }}
            <textarea
              v-model="reason"
              required
              maxlength="500"
            /></label>
          <template v-if="assessment">
            <label v-if="op === 'evaluate'">方式 <select
              v-model="mode"
              required
            >
              <option value="">请选择</option><option value="SELF">自修</option><option value="OUTSOURCE">委外</option>
            </select></label>
            <label>已核预估费用（元） <input
              v-model="amount"
              required
              type="number"
              min="0"
              step="0.01"
            ></label>
            <label v-if="op === 'to-backlog'">停机类型 <select
              v-model="mode"
              required
            >
              <option value="">请选择</option><option value="SWITCH">切换备机</option><option value="UNIT">装置停工</option>
            </select></label>
            <label v-if="op === 'evaluate' || op === 'to-backlog'">预估工时 <input
              v-model="hours"
              required
              type="number"
              min="0.01"
              step="0.01"
            ></label>
          </template>
          <label v-if="territory">停机需求 <select
            v-model="shutdown"
            required
          >
            <option value="">请核实</option><option value="yes">需要</option><option value="no">无需</option>
          </select></label>
          <template v-if="dispatch">
            <p>按原单专业、装置和维修方式核对派工建议。可在当前名录内调整。</p>
            <label v-if="work.repairMode === 'OUTSOURCE'">驻厂单位 <select
              v-model="company"
              required
            >
              <option value="">请选择</option>
              <option
                v-for="c in data.companies"
                :key="c.id"
                :value="c.id"
                :disabled="!c.linkedOrgId"
              >
                {{ c.name }} {{ !c.linkedOrgId ? "（无接单组织）" : c.id === data.recommendedCompanyId ? "（建议）" : "" }}
              </option>
            </select></label>
            <label v-else>执行单位 <select
              v-model="unit"
              required
            >
              <option value="">请选择</option><option
                v-for="o in work.units"
                :key="o.id"
                :value="o.id"
              >
                {{ o.name }} {{ o.id === data.recommendedOrgId ? "（建议）" : "" }}
              </option>
            </select></label>
            <p>无账号外委的接单责任待确认，不可代签。</p>
          </template>
          <button class="inspection-primary">
            确认{{ labels[op] }}
          </button>
        </fieldset>
      </form>
      <h2>办理历史</h2>
      <div class="scroll">
        <table>
          <thead><tr><th>版本</th><th>时间</th><th>动作</th><th>结果</th><th>依据</th><th>办理人编号</th></tr></thead>
          <tbody>
            <tr
              v-for="s in data.steps"
              :key="s.version"
            >
              <td>{{ s.version }}</td><td>{{ formatDateTime(s.at) }}</td><td>{{ labels[s.action ?? ""] ?? s.action }}</td>
              <td>{{ formatState(s.status) }}</td><td class="wrap">
                {{ s.reason ?? s.description ?? s.unit ?? "" }}
                <span v-if="s.shutdown != null">{{ s.shutdown ? "需停机" : "无需停机" }}</span>
                <span v-if="s.estimate != null">{{ s.mode === "SELF" ? "自修" : "委外" }} · {{ s.estimate }} 元</span>
                <span v-if="s.hours != null"> · {{ s.hours }} 工时</span>
                <span v-if="s.approval"> 审批实例 {{ s.approval }}</span>
              </td><td>{{ s.actor ?? "系统回写" }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <details>
        <summary>原单规则版本</summary>
        <p
          v-for="(value, key) in work.pinned"
          :key="key"
        >
          {{ key }} · {{ value }}
        </p>
      </details>
    </template>
  </section>
</template>
