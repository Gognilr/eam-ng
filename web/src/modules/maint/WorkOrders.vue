<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useInspectionRead } from "../inspection/requests";
import { listDictionaries } from "@/api/attr";
import { client, unwrap } from "@/api/client";
import { getEquipmentInstallations } from "@/api/equipment-history";
import type { components } from "@/api/generated/schema";
import { errorMessage } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";
import { formatDateTime } from "@/utils/date-time";

type Model = components["schemas"];
type Work = Model["WorkView"];
const props = defineProps<{ equipmentId: string; installationId?: string }>();
const auth = useAuthStore();
const orders = ref<Work[]>([]),
  installs = ref<Model["EquipmentInstallationSummary"][]>([]);
const open = ref(false),
  busy = ref(false);
const note = ref(""),
  incident = ref(""),
  symptom = ref(""),
  selected = ref("");
const hours = ref<number | string>("");
const current = ref<Work>(),
  op = ref(""),
  text = ref(""),
  money = ref<number | string>(""),
  shutdown = ref(""),
  unit = ref("");
const suspendReasons = ref<{ code: string; name: string }[]>([]);
const labels: Record<string, string> = {
  suspend: "暂停",
  resume: "恢复作业",
  start: "在线开工",
  log: "追加过程记录",
  "record-completion": "登记完工原件",
  "record-side-materials": "登记机旁实耗",
  "record-side-return": "登记机旁退料",
  complete: "提交完工",
  "complete-temporary": "临时处理并跟踪",
  feedback: "引用完工记录反馈",
  accept: "验收通过",
  "accept-fail": "退回返修",
  describe: "改述现象",
  "confirm-repair": "确认自修及预估费用",
  "confirm-shutdown": "确认停机需求",
  "territory-confirm": "属地确认",
  evaluate: "确认内部评估",
  reject: "评估驳回",
  submit: "提交",
  take: "接单",
  dispatch: "派工",
  reassign: "改派",
  refuse: "拒单",
  return: "退回",
  cancel: "取消",
  create: "报修",
  APPROVED: "审批通过",
  RETURNED: "审批退回",
  REJECTED: "审批驳回",
  WITHDRAWN: "撤回",
};
const states: Record<string, string> = {
  IN_PROGRESS: "执行中",
  PENDING_ACCEPTANCE: "待验收",
  CLOSED: "已关闭",
  DRAFT: "草稿",
  PENDING_DISPATCH: "待派工",
  PENDING_APPROVAL: "审批中",
  PENDING_TAKE: "待接单",
  PREPARING: "开工准备",
  CANCELLED: "已取消",
  PENDING_TERRITORY: "待属地确认",
  PENDING_EVALUATION: "待评估",
  REJECTED: "已驳回",
};
let generation = 0;
let lastDraft: { fingerprint: string; key: string } | undefined;
watch(
  [() => auth.user, () => props.equipmentId, () => props.installationId],
  () => {
    generation++;
    lastDraft = undefined;
    open.value = busy.value = false;
    orders.value = [];
    installs.value = [];
    current.value = undefined;
    selected.value = incident.value = symptom.value = note.value = "";
    choose("");
  },
);
function blankRepair() {
  return {
    part: "",
    mode: "",
    cause: "",
    measure: "",
    repairResult: "",
    techStatus: "",
  };
}
const repair = ref(blankRepair());
const quickFields = [
  { key: "part", name: "部位" }, { key: "mode", name: "故障模式" },
  { key: "cause", name: "原因" }, { key: "measure", name: "措施" },
] as const;
type Field = typeof quickFields[number]["key"];
const selectedPicks = ref<Model["FailurePicks"]>({});
const quick = useInspectionRead(() => ["complete", "complete-temporary"].includes(op.value) ? current.value?.id : undefined,
  (id, signal) => client.GET("/api/v1/maint/work-orders/{id}/failure-choices", {
    signal, params: { path: { id } },
  }).then(unwrap), false);
function candidates(key: Field) {
  return quick.data.value?.filter(c => c.kind === key.toUpperCase() && c.name && c.code) ?? [];
}
function pick(key: Field, event: Event) {
  const code = (event.target as HTMLSelectElement).value;
  const option = candidates(key).find(v => v.code === code);
  selectedPicks.value[key] = option?.code;
  repair.value[key] = option?.name ?? "";
}
function completion(): Model["RepairRecord"] {
  const picks: Model["FailurePicks"] = {};
  for (const { key } of quickFields) {
    const code = selectedPicks.value[key];
    if (code && candidates(key).some(v => v.code === code && v.name === repair.value[key])) picks[key] = code;
  }
  return Object.keys(picks).length ? { ...repair.value, picks } : { ...repair.value };
}
const links = ref<Model["FollowUpLink"][]>([]);
const fact = ref("");
const followReady = ref(false);
const selectedFact = computed(() =>
  links.value.find((x) => !x.parent && x.factId === fact.value),
);
function chooseFact() {
  selectedPicks.value.part = selectedPicks.value.measure = undefined;
  repair.value.part = selectedFact.value?.part ?? "";
  repair.value.measure = selectedFact.value?.measure ?? "";
}
function showLinked(row: Model["FollowUpLink"]) {
  void run(() => read({ id: row.orderId, version: row.version }), show);
}
const photoId = ref(""),
  shutdownStart = ref(""),
  shutdownEnd = ref("");
const returnLines = ref<Model["ReturnChoice"][]>([]);
const returnId = ref("");
const returnQty = ref<number | string>("");
const remaining = computed(
  () =>
    returnLines.value.find((x) => x.lineId === returnId.value)?.remaining ?? 0,
);
const original = ref<Model["CompletionLogView"]>();
type Used = Model["UsedSideItem"];
const usage = ref<Model["SideUsageView"]>();
const used = ref<Used[]>([]);
function addLine() {
  used.value.push({ storeId: "", itemId: "", part: "", quantity: 0 });
}
function choice(itemId: string) {
  return usage.value?.choices?.find((x) => x.itemId === itemId);
}
function choose(cmd: string) {
  used.value = [];
  usage.value = undefined;
  repair.value = blankRepair();
  selectedPicks.value = {};
  op.value = cmd;
  original.value = undefined;
  photoId.value = shutdownStart.value = shutdownEnd.value = "";
  const id = current.value?.id;
  links.value = [];
  fact.value = "";
  followReady.value = false;
  if ((cmd === "complete-temporary" || cmd === "follow-ups") && id) {
    if (cmd === "complete-temporary") repair.value.repairResult = "TEMPORARY";
    void run(
      () =>
        client
          .GET("/api/v1/maint/work-orders/{id}/follow-ups", {
            params: { path: { id } },
          })
          .then(unwrap),
      (data) => {
        if (current.value?.id !== id || op.value !== cmd) return;
        links.value = data;
        followReady.value = true;
      },
    );
  }
  suspendReasons.value = [];
  if (cmd === "suspend" && id) {
    void run(listDictionaries, (dicts) => {
      if (current.value?.id !== id || op.value !== cmd) return;
      suspendReasons.value = (
        dicts.find((d) => d.code === "WO_SUSPEND_REASON")?.items ?? []
      ).flatMap((x) =>
        x.enabled && x.code && x.name ? [{ code: x.code, name: x.name }] : [],
      );
    });
  }
  returnLines.value = [];
  returnQty.value = "";
  returnId.value = "";
  if (cmd === "record-side-return" && id) {
    void run(
      () =>
        client
          .GET("/api/v1/maint/work-orders/{id}/logs/side-returns", {
            params: { path: { id } },
          })
          .then(unwrap),
      (data) => {
        if (current.value?.id === id && op.value === cmd)
          returnLines.value = data;
      },
    );
  }
  if (cmd === "record-side-materials" && id) {
    void run(
      () =>
        client
          .GET("/api/v1/maint/work-orders/{id}/logs/side-materials", {
            params: { path: { id } },
          })
          .then(unwrap),
      (data) => {
        if (current.value?.id !== id || op.value !== cmd) return;
        usage.value = data;
        used.value = (data.lines ?? []).map((line) => {
          if (line.lineId && data.posted?.includes(line.lineId)) return line;
          return {
            storeId: line.storeId,
            itemId: line.itemId,
            part: line.part,
            quantity: line.quantity,
          };
        });
        if (!used.value.length && data.choices?.length) addLine();
      },
    );
  }
  if (cmd === "record-completion" && id) {
    void run(
      () =>
        client
          .GET("/api/v1/maint/work-orders/{id}/logs", {
            params: { path: { id } },
          })
          .then(unwrap),
      (data) => {
        if (current.value?.id === id && op.value === cmd) original.value = data;
      },
    );
  }
  hours.value = money.value = text.value = unit.value = shutdown.value = "";
}
async function run<T>(request: () => Promise<T>, done: (response: T) => void) {
  if (busy.value) return;
  const start = generation;
  busy.value = true;
  note.value = "";
  try {
    const saved = await request();
    if (start === generation) done(saved);
  } catch (error) {
    if (start === generation) note.value = errorMessage(error);
  } finally {
    if (start === generation) busy.value = false;
  }
}
function load() {
  open.value = true;
  current.value = undefined;
  orders.value = [];
  installs.value = [];
  choose("");
  const equipmentId = props.equipmentId;
  void run(
    async () => {
      const list = await client
        .GET("/api/v1/maint/work-orders", {
          params: { query: { equipmentId } },
        })
        .then(unwrap);
      const history = auth.can("maint:wo:create")
        ? await getEquipmentInstallations(equipmentId, 1, props.installationId)
        : undefined;
      return { list, history };
    },
    ({ list, history }) => {
      orders.value = list.filter((x) => x.equipmentId === equipmentId);
      installs.value = (history?.items ?? []).filter(
        (x) =>
          x.equipmentId === equipmentId &&
          x.locationId &&
          x.id &&
          (!props.installationId || x.id === props.installationId),
      );
      selected.value =
        installs.value.length === 1 ? (installs.value[0]?.id ?? "") : "";
    },
  );
}
async function read(row: Work) {
  if (!row.id) throw new Error("工单回执缺少编号");
  const data = await client
    .GET("/api/v1/maint/work-orders/{id}", { params: { path: { id: row.id } } })
    .then(unwrap);
  if (
    data.id !== row.id ||
    data.equipmentId !== props.equipmentId ||
    data.version !== row.version
  )
    throw new Error("工单已变更，请刷新核对");
  return data;
}
function show(row: Work) {
  current.value = row;
  choose("");
  orders.value = [row, ...orders.value.filter((x) => x.id !== row.id)];
}
function report() {
  const source = installs.value.find((x) => x.id === selected.value);
  if (
    !source?.id ||
    !source.locationId ||
    !symptom.value.trim() ||
    !incident.value
  )
    return;
  const body = {
    equipmentId: props.equipmentId,
    locationId: source.locationId,
    installationId: source.id,
    occurredAt: incident.value.replace(/T..:..$/, "$&:00") + "+08:00",
    symptom: symptom.value.trim(),
  };
  const fingerprint = JSON.stringify(body);
  if (lastDraft?.fingerprint !== fingerprint)
    lastDraft = { fingerprint, key: crypto.randomUUID() };
  const key = lastDraft.key;
  void run(
    () =>
      client
        .POST("/api/v1/maint/desk", { body: { report: body, photos: [] },
          params: { header: { "Idempotency-Key": key } } })
        .then(unwrap)
        .then((receipt) => read({ id: receipt.id, version: receipt.appliedVersion })),
    (row) => {
      lastDraft = undefined;
      symptom.value = incident.value = "";
      show(row);
    },
  );
}
const amount = computed(() =>
  ["evaluate", "confirm-repair"].includes(op.value),
);
const stops = computed(() =>
  ["confirm-shutdown", "territory-confirm"].includes(op.value),
);
const explanation = computed(() =>
  [
    "return",
    "cancel",
    "refuse",
    "reject",
    "reassign",
    "describe",
    "log",
    "feedback",
    "accept",
    "accept-fail",
  ].includes(op.value),
);
const ready = computed(() =>
  op.value === "record-side-return"
    ? !!returnId.value &&
      !!text.value.trim() &&
      Number(returnQty.value) > 0 &&
      Number(returnQty.value) <= remaining.value
    : op.value === "suspend"
      ? suspendReasons.value.some((x) => x.code === text.value)
      : op.value === "record-side-materials"
        ? used.value.length > 0 &&
          used.value.every(
            (row) =>
              row.part.trim() &&
              row.quantity > 0 &&
              !!choice(row.itemId)?.storeId,
          )
        : op.value === "record-completion"
          ? !!photoId.value &&
            !!original.value?.photos?.some((p) => p.id === photoId.value) &&
            !!shutdownStart.value &&
            shutdownEnd.value > shutdownStart.value
          : op.value === "complete-temporary"
            ? followReady.value &&
              (fact.value === "new" || !!selectedFact.value) &&
              Object.values(repair.value).every((v) => v.trim())
            : op.value === "complete"
              ? Object.values(repair.value).every((v) => v.trim())
              : amount.value
                ? money.value !== "" &&
                  Number(money.value) >= 0 &&
                  (op.value !== "evaluate" || Number(hours.value) > 0)
                : stops.value
                  ? !!shutdown.value
                  : explanation.value
                    ? !!text.value.trim() &&
                      (op.value !== "reassign" || !!unit.value)
                    : op.value === "dispatch"
                      ? !!unit.value
                      : true,
);
function perform() {
  const id = current.value?.id,
    version = current.value?.version,
    action = op.value;
  if (
    !id ||
    version === undefined ||
    !current.value?.availableActions?.includes(action) ||
    !ready.value
  )
    return;
  if (action === "complete-temporary") {
    const body: Model["TemporaryCompletion"] = {
      version,
      record: completion(),
      newFact: fact.value === "new",
    };
    if (!body.newFact) body.factId = fact.value;
    void run(
      () =>
        client
          .POST("/api/v1/maint/work-orders/{id}/actions/complete-temporary", {
            params: { path: { id } },
            body,
          })
          .then(unwrap)
          .then(read),
      show,
    );
    return;
  }
  if (action === "record-side-return") {
    void run(
      () =>
        client
          .POST("/api/v1/maint/work-orders/{id}/logs/side-returns", {
            params: { path: { id } },
            body: {
              version,
              lineId: returnId.value,
              quantity: Number(returnQty.value),
              reason: text.value.trim(),
            },
          })
          .then(unwrap)
          .then(read),
      show,
    );
    return;
  }
  if (action === "record-side-materials") {
    const lines = used.value.map((row) => ({
      ...row,
      storeId: choice(row.itemId)?.storeId ?? "",
      part: row.part.trim(),
    }));
    void run(
      () =>
        client
          .POST("/api/v1/maint/work-orders/{id}/logs/side-materials", {
            params: { path: { id } },
            body: { version, lines },
          })
          .then(unwrap)
          .then(read),
      show,
    );
    return;
  }
  if (action === "record-completion") {
    const beijing = (value: string) =>
      value.replace(/T..:..$/, "$&:00") + "+08:00";
    const data = {
      version,
      photoId: photoId.value,
      shutdownStart: beijing(shutdownStart.value),
      shutdownEnd: beijing(shutdownEnd.value),
    };
    void run(
      () =>
        client
          .POST("/api/v1/maint/work-orders/{id}/logs", {
            params: { path: { id } },
            body: data,
          })
          .then(unwrap)
          .then(read),
      show,
    );
    return;
  }
  const body: Model["WorkCommand"] = { version };
  if (amount.value) {
    body.repairMode = "SELF";
    body.estCostTotal = Number(money.value);
  }
  if (action === "evaluate") body.estimatedHours = Number(hours.value);
  if (stops.value) body.needShutdown = shutdown.value === "yes";
  if (action === "describe") body.symptom = text.value.trim();
  else if (explanation.value || action === "suspend")
    body.reason = text.value.trim();
  if (action === "complete") body.record = completion();
  if (action === "dispatch" || action === "reassign")
    body.execOrgId = unit.value;
  void run(
    () =>
      client
        .POST("/api/v1/maint/work-orders/{id}/actions/{action}", {
          params: { path: { id, action } },
          body,
        })
        .then(unwrap)
        .then(read),
    show,
  );
}
</script>

<template>
  <section
    data-work-orders
    aria-label="故障报修与工单"
  >
    <button
      type="button"
      :disabled="busy"
      @click="load"
    >
      {{ open ? "刷新工单" : "故障报修与工单" }}
    </button>
    <fieldset
      v-if="open"
      :disabled="busy"
    >
      <legend>本实物维修记录</legend>
      <div
        v-if="auth.can('maint:wo:create')"
        class="line"
      >
        <label>发生时的安装
          <select v-model="selected">
            <option value="">请选择安装记录</option>
            <option
              v-for="row in installs"
              :key="row.id"
              :value="row.id"
            >
              {{ row.tagNo }} · {{ formatDateTime(row.installedAt) }} 起，{{
                formatDateTime(row.removedAt, "仍在位")
              }}
            </option>
          </select>
        </label>
        <label>现场时间（北京）<input
          v-model="incident"
          type="datetime-local"
          step="1"
        ></label>
        <label>故障现象<textarea
          v-model="symptom"
          maxlength="500"
        /></label>
        <button
          type="button"
          data-report
          :disabled="!selected || !incident || !symptom.trim()"
          @click="report"
        >
          建立报修草稿
        </button>
      </div>
      <p v-if="!orders.length && !busy">
        本实物暂无可见工单
      </p>
      <div class="line">
        <button
          v-for="row in orders"
          :key="row.id"
          type="button"
          @click="run(() => read(row), show)"
        >
          {{ row.docNo }} · {{ states[row.status ?? ""] ?? row.status }}
        </button>
      </div>
      <article v-if="current">
        <p
          v-if="current.blockedReason"
          role="status"
        >
          {{ current.blockedReason }}
        </p>
        <h3>
          {{ current.docNo }} · {{ current.equipmentCode }} ·
          {{ current.tagNo }}
        </h3>
        <RouterLink
          v-if="current.id && $router?.hasRoute('maint.work-order.detail')"
          :to="{ name: 'maint.work-order.detail', params: { id: current.id } }"
        >
          查看报修原件、来源和派工记录
        </RouterLink>
        <p>{{ formatDateTime(current.occurredAt) }}　{{ current.symptom }}</p>
        <p>
          预估费用 {{ current.estCostTotal ?? "未确认" }}　停机需求
          {{
            current.needShutdown == null
              ? "未确认"
              : current.needShutdown
                ? "需停机"
                : "无需停机"
          }}
        </p>
        <div class="line">
          <template
            v-for="cmd in current.availableActions"
            :key="cmd"
          >
            <button
              v-if="labels[cmd]"
              type="button"
              :data-action="cmd"
              @click="choose(cmd)"
            >
              {{ labels[cmd] }}
            </button>
          </template>
        </div>
        <button
          type="button"
          :disabled="busy"
          data-links
          @click="choose('follow-ups')"
        >
          查看关联工单
        </button>
        <div v-if="op === 'follow-ups'">
          <p v-if="followReady && !links.length">
            暂无可查看的关联工单。
          </p>
          <button
            v-for="row in links"
            :key="row.orderId"
            type="button"
            :disabled="busy"
            @click="showLinked(row)"
          >
            {{ row.parent ? "原工单" : "跟踪工单" }} · {{ row.docNo }} ·
            {{ row.part }} · {{ row.measure }}
          </button>
        </div>
        <div
          v-if="op && op !== 'follow-ups'"
          class="line"
        >
          <template v-if="op === 'record-side-return'">
            <label>原用料行<select v-model="returnId">
              <option
                disabled
                value=""
              >选择已入账原行</option>
              <option
                v-for="row in returnLines"
                :key="row.lineId"
                :value="row.lineId"
                :disabled="!row.remaining"
              >
                {{ row.name }} · {{ row.part }} · 原用 {{ row.quantity
                }}{{ row.unit }} · 可退 {{ row.remaining }}{{ row.unit }} ·
                {{ row.lineId?.slice(-8) }}
              </option>
            </select></label>
            <label>实际退回量<input
              v-model.number="returnQty"
              type="number"
              data-back
              min="0"
              :max="remaining"
              step="0.0001"
            ></label>
            <label>退回原因<textarea
              v-model="text"
              maxlength="500"
            /></label>
            <p>登记后随完工入账。可退数量已扣除待入账的退回。</p>
          </template>
          <template v-if="op === 'record-side-materials' && usage">
            <p>
              仅登记本次全部来自机旁库的实际装用。完工时扣减，已记账行保持不变。
            </p>
            <p v-if="!usage.choices?.length">
              当前没有可选机旁物料，请核对保管单位及库别。
            </p>
            <div
              v-for="(row, i) in used"
              :key="row.lineId || i"
              class="line"
            >
              <span v-if="row.lineId">已记账 · {{ choice(row.itemId)?.storeName }} ·
                {{ choice(row.itemId)?.itemName }} · {{ row.part }} ·
                {{ row.quantity }} {{ choice(row.itemId)?.unit }}</span>
              <template v-else>
                <label>机旁物料<select
                  v-model="row.itemId"
                  data-item
                >
                  <option value="">选择库和物料</option>
                  <option
                    v-for="c in usage.choices"
                    :key="c.itemId"
                    :value="c.itemId"
                  >
                    {{ c.storeName }} · {{ c.itemName }}（{{ c.unit }}）
                  </option>
                </select></label>
                <label>装用部位<input
                  v-model="row.part"
                  maxlength="120"
                  data-part
                ></label>
                <label>实耗数量<input
                  v-model.number="row.quantity"
                  data-qty
                  type="number"
                  min="0.0001"
                  step="0.0001"
                ></label>
                <button
                  type="button"
                  @click="used.splice(i, 1)"
                >
                  移除此行
                </button>
              </template>
            </div>
            <button
              v-if="usage.choices?.length"
              type="button"
              data-add-line
              @click="addLine"
            >
              追加装用行
            </button>
          </template>
          <template v-if="op === 'record-completion'">
            <p v-if="original?.current">
              本轮已登记停机
              {{ original.current.minutes }} 分钟。再次登记会保留先前原件。
            </p>
            <p v-if="original && !original.photos?.length">
              本单还没有可选照片，请先核实附件关联。
            </p>
            <label>完工照片<select
              v-model="photoId"
              data-photo
            >
              <option value="">选择本单已有照片</option>
              <option
                v-for="file in original?.photos"
                :key="file.id"
                :value="file.id"
              >
                {{ file.name }}
              </option>
            </select></label>
            <label>实际停机开始（北京）<input
              v-model="shutdownStart"
              type="datetime-local"
              data-stop
            ></label>
            <label>实际停机结束（北京）<input
              v-model="shutdownEnd"
              type="datetime-local"
              data-end
            ></label>
          </template>
          <template v-if="op === 'complete' || op === 'complete-temporary'">
            <label v-if="op === 'complete-temporary'">临时处理依据<select
              v-model="fact"
              data-fact
              :disabled="!followReady"
              @change="chooseFact"
            >
              <option
                value=""
                disabled
              >选择已有处理或登记新处理</option>
              <option
                v-for="row in links.filter((x) => !x.parent)"
                :key="row.factId"
                :value="row.factId"
              >
                沿用 {{ row.docNo }} · {{ row.part }} · {{ row.measure }}
              </option>
              <option value="new">新处理，生成跟踪草稿</option>
            </select></label>
            <p
              v-if="quick.failure.value"
              role="alert"
            >
              {{ quick.failure.value }}
            </p>
            <div
              v-for="field in quickFields"
              :key="field.key"
            >
              <label v-if="candidates(field.key).length && !(selectedFact && ['part','measure'].includes(field.key))">
                常用{{ field.name }}
                <select
                  :value="selectedPicks[field.key] ?? ''"
                  @change="pick(field.key, $event)"
                >
                  <option value="">手工填写</option>
                  <option
                    v-for="c in candidates(field.key)"
                    :key="c.code"
                    :value="c.code"
                  >
                    {{ c.source === "BOM" ? "设备清单 · " : "" }}{{ c.parent ? c.parent + " · " : "" }}{{ c.name }}
                  </option>
                </select>
              </label>
            </div>
            <label>故障部位<input
              v-model="repair.part"
              :readonly="!!selectedFact"
              maxlength="120"
              @input="selectedPicks.part = undefined"
            ></label>
            <label>故障模式<input
              v-model="repair.mode"
              maxlength="120"
              @input="selectedPicks.mode = undefined"
            ></label>
            <label>原因<textarea
              v-model="repair.cause"
              maxlength="500"
              @input="selectedPicks.cause = undefined"
            />
            </label>
            <label>处理措施<textarea
              v-model="repair.measure"
              :readonly="!!selectedFact"
              maxlength="500"
              @input="selectedPicks.measure = undefined"
            />
            </label>
            <label v-if="op === 'complete'">修复程度<select v-model="repair.repairResult">
              <option value="">请选择</option>
              <option value="FULL">完全修复</option>
            </select></label>
            <label>技术状况<select
              v-model="repair.techStatus"
              data-tech
            >
              <option value="">请选择</option>
              <option value="GOOD">完好</option>
              <option value="DEFECTIVE">有缺陷</option>
              <option value="BAD">不完好</option>
            </select></label>
          </template>
          <label v-if="amount">自修预估费用（元）<input
            v-model="money"
            type="number"
            min="0"
            step="0.01"
          ></label>
          <label v-if="op === 'evaluate'">预估工时（小时）<input
            v-model="hours"
            type="number"
            min="0.01"
            step="0.01"
          ></label>
          <template v-if="op === 'suspend'">
            <label>暂停原因<select v-model="text">
              <option
                disabled
                value=""
              >请选择原因</option>
              <option
                v-for="r in suspendReasons"
                :key="r.code"
                :value="r.code"
              >
                {{ r.name }}
              </option>
            </select></label>
            <p>暂停后需重新核实作业依据。未取得恢复依据时，工单将保持暂停。</p>
          </template>
          <label v-if="stops">停机需求<select v-model="shutdown">
            <option value="">请选择</option>
            <option value="yes">需停机</option>
            <option value="no">无需停机</option>
          </select></label>
          <label v-if="explanation">{{
            op === "describe"
              ? "故障现象"
              : op === "log"
                ? "过程记录"
                : "办理意见或原因"
          }}<textarea
            v-model="text"
            maxlength="500"
          />
          </label>
          <label v-if="op === 'dispatch' || op === 'reassign'">执行单位<select v-model="unit">
            <option value="">请选择</option>
            <option
              v-for="org in current.units"
              :key="org.id"
              :value="org.id"
            >
              {{ org.name }}
            </option>
          </select></label>
          <button
            type="button"
            data-confirm
            :disabled="!ready"
            @click="perform"
          >
            确认办理 · {{ labels[op] }}
          </button>
          <button
            type="button"
            @click="choose('')"
          >
            返回
          </button>
        </div>
        <ol>
          <li
            v-for="(step, index) in current.history"
            :key="index"
          >
            {{ formatDateTime(step.at) }} ·
            {{ labels[step.action ?? ""] ?? step.action }} {{ step.reason }}
            <p v-if="step.record">
              {{ step.record.part }} · {{ step.record.mode }} ·
              {{ step.record.cause }} · {{ step.record.measure }}
            </p>
          </li>
        </ol>
      </article>
    </fieldset>
    <p
      v-if="note"
      role="alert"
    >
      {{ note }}
    </p>
  </section>
</template>
<style scoped>
fieldset {
  border: 1px solid currentColor;
  padding: 12px;
  min-width: 0;
}
.line {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  align-items: end;
  margin-block: 8px;
}
label {
  display: grid;
  gap: 4px;
  max-width: 100%;
}
select {
  max-width: 100%;
}
p {
  overflow-wrap: anywhere;
}
</style>
