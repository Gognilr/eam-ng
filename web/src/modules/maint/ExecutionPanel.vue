<script setup lang="ts">
import { useAuthStore } from "@/app/stores/auth";
import { computed, ref } from "vue";
import { client, unwrap } from "@/api/client";
import { formatDateTime } from "@/utils/date-time";
import { useInspectionRead, useInspectionWrite } from "../inspection/requests";
import AnomalyPhotos from "../inspection/components/AnomalyPhotos.vue";
import { detailRoute, labels, type Schema } from "./desk";

const props = defineProps<{ id: string; version: number }>();
const emit = defineEmits<{ changed: [] }>();
const { data, busy, failure } = useInspectionRead(() => props.id, async (id, signal) => {
  const view = await client.GET("/api/v1/maint/execution/{id}", { signal, params: { path: { id } } }).then(unwrap);
  if (view.id !== id || view.version !== props.version) throw new Error("原单已变化，请重读原单。");
  return view;
});
const write = useInspectionWrite();
const action = ref("");
const search = ref("");
const evidence = ref<string>();
const image = useInspectionRead(() => evidence.value, (fileId, signal) =>
  client.GET("/api/v1/maint/desk/{id}/photos/{fileId}", { signal, params: { path: { id: props.id, fileId } } }).then(unwrap));
const sourceNames: Record<string, string> = { SIDE: "车间机旁", SERVICE: "运维自有", WAREHOUSE: "仓储部" };
const filtered = computed(() => (data.value?.positions ?? []).filter(x =>
  [x.storeName, x.name, x.code].some(s => s?.includes(search.value.trim()))));
const finishing = computed(() => ["complete", "complete-temporary"].includes(action.value));
const choices = useInspectionRead(() => finishing.value ? props.id : undefined, (id, signal) =>
  client.GET("/api/v1/maint/work-orders/{id}/failure-choices", { signal, params: { path: { id } } }).then(unwrap));
const fields = { part: "部位", mode: "故障模式", cause: "原因", measure: "措施" } as const;
const ratings = ["质量", "及时性", "安全", "文明施工"];
const draft = () => ({
  text: "", original: "", name: "", unit: "", code: "", item: "", source: "", quantity: "", reference: "",
  start: "", end: "", photo: "", part: "", mode: "", cause: "", measure: "", status: "", company: "",
  expected: "", accessories: "", kind: "", unitKind: "", price: "", from: "", to: "", date: "", coefficient: "",
  scores: [5, 5, 5, 5],
});
const form = ref(draft());
const photos = ref<Schema["ReportPhoto"][]>([]);
const uploading = ref(false);
const password = ref("");
const lines = ref<Schema["UsedSideItem"][]>([]);
const message = ref("");
const issue = computed(() => ["issue", "prepare-parts"].includes(action.value));
const linked = computed(() => ["use", "handover", "reverse-use", "replace-part", "return-stock"].includes(action.value));
const originType = computed(() => ["replace-part", "reverse-use"].includes(action.value) ? "use" : "issue");
const origins = computed(() => data.value?.movements?.filter(x => x.action === originType.value && (x.remaining ?? 0) > 0));
const auth = useAuthStore();
const repairStates: Record<string, string> = {
  REGISTERED: "已登记", OUT_PENDING: "已核对出厂，待设备回写", OUT: "已出厂",
  BACK_PENDING: "已核对返厂，待设备回写", RETURNED: "已返厂", REJECTED: "审批未通过", CANCELLED: "已取消",
};
const needsPhoto = computed(() => ["record-completion", "outsource"].includes(action.value));
const detailText: Record<string, string> = {
  arrive: "扫描原设备或位置码", start: "开工说明（当班许可由系统另核）", log: "实际工作内容",
  feedback: "属地核对意见", accept: "验收意见", "sign-accept": "合格意见", "accept-fail": "不合格原因",
  handover: "交接双方与依据", use: "实际装用部位", "reverse-use": "冲正原因", "return-stock": "实际退回依据",
  "replace-part": "更换部位与拆装说明", "record-side-return": "退料原因", qc: "实测记录或见证人未到说明",
  outsource: "送修内容", cost: "改价原因（改价必填）",
};
function select(op: string) {
  form.value = draft();
  message.value = password.value = "";
  photos.value = [];
  lines.value = [...(data.value?.priorUsage?.lines ?? [])];
  action.value = op;
}
function addLine() {
  const f = form.value;
  const row = data.value?.priorUsage?.choices?.find(i => i.itemId === f.item);
  if (!row?.itemId || !row.storeId || !f.part.trim() || !(Number(f.quantity) > 0)) return;
  lines.value.push({ itemId: row.itemId, storeId: row.storeId, part: f.part.trim(), quantity: Number(f.quantity) });
  f.item = f.quantity = f.part = "";
}
function command(op: string): Schema["ExecutionInput"] | undefined {
  const f = form.value;
  const version = props.version;
  const input: Schema["ExecutionInput"] = { version };
  const qty = Number(f.quantity);
  if (detailText[op] || op === "suspend") input.text = f.text.trim() || undefined;
  if (issue.value) {
    input.quantity = qty;
    input.source = f.source;
    if (f.source === "SIDE") {
      const row = data.value?.positions?.find(r => r.itemId === f.item);
      if (!row?.itemId || !row.storeId) return;
      input.itemId = row.itemId;
      input.storeId = row.storeId;
    } else Object.assign(input, { name: f.name, unit: f.unit, reference: f.reference });
  }
  if (linked.value || op === "cost" || op === "qc") {
    input.original = f.original;
    if (op !== "qc") input.quantity = qty;
  }
  if (op === "record-side-materials") {
    if (f.item || f.part || f.quantity || !lines.value.length) return;
    input.usage = { version, lines: lines.value };
  }
  if (op === "record-side-return") input.returned = { version, lineId: f.original, quantity: qty, reason: f.text };
  if (needsPhoto.value) {
    const photoId = f.photo || photos.value[0]?.fileId;
    if (!photoId || photos.value.length + Number(!!f.photo) !== 1) return;
    if (op === "outsource") Object.assign(input, {
      photoId, companyId: f.company, expectedBack: f.expected, accessories: f.accessories,
    });
    else {
      if (f.end <= f.start) return;
      input.completion = { version, photoId, shutdownStart: new Date(f.start).toISOString(), shutdownEnd: new Date(f.end).toISOString() };
    }
  }
  if (op === "cost") {
    input.workDate = f.date;
    input.price = f.price === "" ? undefined : Number(f.price);
    input.coefficient = f.coefficient || undefined;
  }
  if (op === "publish-rate") input.rate = {
    kind: f.kind, code: f.code, unitKind: f.unitKind || undefined, name: f.name || undefined, unit: f.unit || undefined,
    price: Number(f.price), fromDate: f.from, toDate: f.to || undefined,
  };
  if (finishing.value) {
    const picks: Schema["FailurePicks"] = {};
    for (const key of Object.keys(fields) as (keyof typeof fields)[]) {
      const items = choices.data.value?.filter(item => item.kind === key.toUpperCase() && item.name === f[key]);
      if (items?.length === 1) picks[key] = items[0]?.code;
    }
    input.repair = { part: f.part, mode: f.mode, cause: f.cause, measure: f.measure, techStatus: f.status, picks,
      repairResult: op === "complete" ? "FULL" : "TEMPORARY" };
    if (op === "complete-temporary") {
      input.newFact = f.original === "new";
      if (!input.newFact) input.original = f.original;
    }
  }
  if (op === "sign-accept") input.ratings = f.scores;
  return input;
}
function submit() {
  const op = action.value;
  if (uploading.value || !data.value?.availableActions?.includes(op)) return;
  const body = command(op);
  if (!body) { message.value = "请核对必填资料、时段和照片数量，直接领用请先加入明细。"; return; }
  const id = props.id;
  const credential = password.value;
  password.value = message.value = "";
  void write.submit({ op, id, body }, (key, signal) => {
    const header = { "Idempotency-Key": key };
    if (op === "sign-accept") return client.POST("/api/v1/maint/execution/{id}/actions/sign-accept", {
      signal, params: { path: { id }, header }, body: { input: body, password: credential },
    }).then(unwrap);
    return client.POST("/api/v1/maint/execution/{id}/actions/{action}", {
      signal, params: { path: { id, action: op }, header }, body,
    }).then(unwrap);
  }, () => emit("changed"));
}
</script>

<template>
  <section class="execution">
    <h2>现场执行与验收</h2>
    <p v-if="busy">
      正在核对本轮依据…
    </p>
    <p
      v-if="failure || message || write.failure.value"
      role="alert"
    >
      {{ failure || message || write.failure.value }}
    </p>
    <template v-if="data && !write.missing.value">
      <div class="inspection-line">
        <button
          v-for="op in data.availableActions"
          :key="op"
          :aria-pressed="action === op"
          :disabled="write.busy.value || uploading || write.conflict.value"
          @click="select(op)"
        >
          {{ labels[op] }}
        </button>
      </div>
      <p v-if="data.status === 'PENDING_ACCEPTANCE' && data.notice">
        {{ data.notice }}
      </p>
      <form
        v-if="action"
        @submit.prevent="submit"
      >
        <fieldset
          class="inspection-stack"
          :disabled="write.busy.value || write.conflict.value"
        >
          <legend>{{ labels[action] }}</legend>
          <div class="inspection-line">
            <label v-if="action === 'suspend'">暂停原因
              <select
                v-model="form.text"
                required
              ><option
                v-for="r in data.reasons"
                :key="r.code"
                :value="r.code"
              >{{ r.name }}</option></select>
            </label>
            <label v-if="issue">来源
              <select
                v-model="form.source"
                required
              ><option
                v-for="(label, code) in sourceNames"
                :key="code"
                :value="code"
              >{{ label }}</option></select>
            </label>
            <label v-if="issue && form.source === 'SIDE' || action === 'record-side-materials'">机旁物料
              <select
                v-model="form.item"
                :required="issue"
              ><option value="">选择库与物料</option>
                <option
                  v-for="p in data.positions"
                  :key="p.itemId"
                  :value="p.itemId"
                >{{ p.storeName }} · {{ p.name }} · {{ p.quantity }} {{ p.unit }}</option>
              </select>
            </label>
            <template v-if="issue && form.source && form.source !== 'SIDE'">
              <label>物料及规格<input
                v-model.trim="form.name"
                required
              ></label><label>单位<input
                v-model.trim="form.unit"
                required
              ></label>
              <label>来源单号及行号<input
                v-model.trim="form.reference"
                :required="action === 'issue'"
              ></label>
            </template>
            <label v-if="linked">原行
              <select
                v-model="form.original"
                required
              ><option
                v-for="row in origins"
                :key="row.id"
                :value="row.id"
              >
                {{ row.fact?.name }} · {{ row.fact?.text || row.fact?.reference }} · 余 {{ row.remaining }} {{ row.fact?.unit }} · {{ formatDateTime(row.at) }}
              </option></select>
            </label>
            <label v-if="action === 'record-side-return'">已入账行<select
              v-model="form.original"
              required
            >
              <option
                v-for="row in data.returnable"
                :key="row.lineId"
                :value="row.lineId"
              >{{ row.name }} · {{ row.part }} · 可退 {{ row.remaining }} {{ row.unit }}</option>
            </select></label>
            <label v-if="issue || linked || ['cost','record-side-return','record-side-materials'].includes(action)">
              {{ action === "cost" ? "工时或台班" : "数量" }}<input
                v-model="form.quantity"
                type="number"
                min="0.0001"
                step="0.0001"
                :required="action !== 'record-side-materials'"
              >
            </label>
            <template v-if="action === 'record-side-materials'">
              <label>装用部位<input v-model="form.part"></label>
              <button
                type="button"
                @click="addLine"
              >
                加入明细
              </button>
              <span>仅填尚未领过的物料，完工时扣库。已入账原行必须保留。</span>
              <span
                v-for="(line, index) in lines"
                :key="index"
              >
                {{ data.positions?.find(p => p.itemId === line.itemId)?.name }} · {{ line.part }} × {{ line.quantity }}
                <button
                  v-if="!line.lineId || !data.priorUsage?.posted?.includes(line.lineId)"
                  type="button"
                  @click="lines.splice(index,1)"
                >移除</button>
              </span>
            </template>
            <label v-if="action === 'qc'">检查项<select
              v-model="form.original"
              required
            >
              <option
                v-for="q in data.quality?.filter(q => q.recordable)"
                :key="q.id"
                :value="q.id"
              >{{ q.kind === "W" ? "见证人未到" : "记录" }} · {{ q.title }}</option>
            </select></label>
            <template v-if="action === 'outsource'">
              <label>送修单位<select
                v-model="form.company"
                required
              ><option
                v-for="c in data.companies"
                :key="c.id"
                :value="c.id"
              >{{ c.name }}</option></select></label>
              <label>预计返厂<input
                v-model="form.expected"
                type="date"
                required
              ></label>
              <label>附件清单<input
                v-model.trim="form.accessories"
                required
              ></label>
            </template>
            <template v-if="action === 'record-completion'">
              <label>实际停机起<input
                v-model="form.start"
                type="datetime-local"
                required
              ></label>
              <label>实际停机止<input
                v-model="form.end"
                type="datetime-local"
                required
              ></label>
            </template>
            <template v-if="needsPhoto">
              <label>本单照片<select v-model="form.photo"><option value="">上传一张照片</option>
                <option
                  v-for="p in data.completion?.photos"
                  :key="p.id"
                  :value="p.id"
                >{{ p.name }}</option>
              </select></label>
              <AnomalyPhotos
                v-if="!form.photo"
                v-model="photos"
                v-model:uploading="uploading"
              />
            </template>
            <template v-if="finishing">
              <label
                v-for="(label,key) in fields"
                :key="key"
              >{{ label }}
                <input
                  v-model.trim="form[key]"
                  :list="'choice-'+key"
                  required
                >
                <datalist :id="'choice-'+key"><option
                  v-for="c in choices.data.value?.filter(x => x.kind === key.toUpperCase())"
                  :key="c.code"
                  :value="c.name"
                /></datalist>
              </label>
              <label>技术状况<select
                v-model="form.status"
                required
              ><option value="GOOD">完好</option><option value="DEFECTIVE">有缺陷</option><option value="BAD">不良</option></select></label>
              <label v-if="action === 'complete-temporary'">跟踪<select
                v-model="form.original"
                required
              >
                <option value="new">本次新处理</option>
                <option
                  v-for="link in data.links?.filter(l => !l.parent)"
                  :key="link.factId"
                  :value="link.factId"
                >沿用 {{ link.docNo }} · {{ link.part }}</option>
              </select></label>
            </template>
            <template v-if="action === 'publish-rate'">
              <label>类别<select
                v-model="form.kind"
                required
                @change="form.code = form.unitKind = ''"
              ><option value="LABOR">人工</option><option value="MACHINE">机具</option></select></label>
              <template v-if="form.kind === 'LABOR'">
                <label>工种<select
                  v-model="form.code"
                  required
                ><option
                  v-for="t in data.trades"
                  :key="t.code"
                  :value="t.code"
                >{{ t.name }}</option></select></label>
                <label>单位类型<select
                  v-model="form.unitKind"
                  required
                ><option value="INTERNAL">内部</option><option value="RESIDENT">驻厂</option><option value="OUTSOURCE">外委</option></select></label>
              </template>
              <template v-else>
                <label>机具编码<input
                  v-model.trim="form.code"
                  required
                ></label><label>名称<input
                  v-model.trim="form.name"
                  required
                ></label>
                <label>计量单位<input
                  v-model.trim="form.unit"
                  required
                ></label>
              </template>
              <label>生效日<input
                v-model="form.from"
                type="date"
                required
              ></label><label>截止日<input
                v-model="form.to"
                type="date"
              ></label>
            </template>
            <template v-if="action === 'cost'">
              <label>工作日<input
                v-model="form.date"
                type="date"
                required
              ></label>
              <label>单价版本<select
                v-model="form.original"
                required
              >
                <option
                  v-for="r in data.rates"
                  :key="r.id"
                  :value="r.id"
                >{{ r.name }} · {{ r.unitKind }} · {{ r.fromDate }} 至 {{ r.toDate || "长期" }} · {{ r.price }} 元/{{ r.unit }}</option>
              </select></label>
              <label>工时系数<select v-model="form.coefficient"><option value="">不加系数</option>
                <option
                  v-for="c in data.coefficients"
                  :key="c.code"
                  :value="c.code"
                >{{ c.name }}</option></select></label>
            </template>
            <label v-if="['publish-rate','cost'].includes(action)">单价（元）<input
              v-model="form.price"
              type="number"
              min="0"
              step="0.01"
              :required="action === 'publish-rate'"
              placeholder="留空取原单价"
            ></label>
            <label v-if="detailText[action]">{{ detailText[action] }}<input
              v-model.trim="form.text"
              maxlength="500"
              :required="!['cost','start'].includes(action)"
            ></label>
            <template v-if="action === 'sign-accept'">
              <label
                v-for="(label,i) in ratings"
                :key="label"
              >{{ label }}<select v-model="form.scores[i]"><option
                v-for="n in 5"
                :key="n"
                :value="n"
              >{{ n }}</option></select></label>
              <label>本人已验收，维修质量符合要求。使用本人签名样<input
                v-model="password"
                autocomplete="current-password"
                type="password"
                placeholder="本人密码"
                required
              ></label>
            </template>
            <button
              class="inspection-primary"
              :disabled="uploading"
            >
              确认{{ labels[action] }}
            </button>
            <button
              type="button"
              :disabled="uploading"
              @click="select('')"
            >
              取消
            </button>
          </div>
        </fieldset>
      </form>
      <details>
        <summary>设备适配件与分仓库存</summary>
        <p>{{ data.unavailable?.join(" · ") }}。机旁列示账面数量和最后变动时间。</p>
        <label>查找物料、编码或仓别 <input
          v-model="search"
          type="search"
        ></label>
        <p
          v-for="p in data.parts?.filter(p => !search || p.name?.includes(search) || p.code?.includes(search))"
          :key="p.id"
        >
          {{ p.code }} {{ p.name }} · BOM {{ p.required ?? "待核" }} {{ p.unit }} · 同编码同单位机旁行 {{ p.matchingItems?.length ?? 0 }}
        </p>
        <p v-if="!filtered.length">
          没有可见的匹配机旁行。
        </p>
        <p
          v-for="p in filtered"
          :key="p.itemId"
        >
          {{ p.storeName }} · {{ p.code }} {{ p.name }} · {{ p.quantity ?? "待核" }} {{ p.unit }} · {{ formatDateTime(p.changedAt) }}
        </p>
      </details>
      <details :open="!!data.movements?.length">
        <summary>领退、装用和换件</summary>
        <p
          v-for="row in data.movements"
          :key="row.id"
        >
          {{ formatDateTime(row.at) }} · {{ labels[row.action ?? ""] }} · {{ sourceNames[row.fact?.source ?? ""] }}
          {{ row.fact?.name }} × {{ row.fact?.quantity }} {{ row.fact?.unit }} {{ row.fact?.text }} {{ row.fact?.reference }}
          <strong v-if="row.action === 'issue'">净耗 {{ row.net }} · 余 {{ row.remaining }}</strong>
        </p>
        <p
          v-for="row in data.directUsage"
          :key="row.lineId"
        >
          完工直领 · {{ row.name }} · {{ row.part }} · 已领 {{ row.issued }} · 登记退回 {{ row.returned }} · 净耗 {{ row.net }} {{ row.unit }}
        </p>
      </details>
      <p
        v-for="r in data.costs"
        :key="String(r.rate?.id) + r.workDate + r.amount"
      >
        {{ r.workDate }} {{ r.rate?.name }} · 原价 {{ r.rate?.price }} · {{ r.price }} × {{ r.quantity }} × {{ r.coefficient }} ＝ {{ r.amount }} 元（试算）{{ r.basis }}
      </p>
      <p
        v-for="item in data.releases"
        :key="item.passId"
      >
        外修回执 · {{ repairStates[item.status ?? ""] ?? "等待核对" }} · {{ item.returnCheck }}
        <strong v-if="item.overdue">已超过预计返厂日期</strong>
        <RouterLink
          v-if="item.passId && auth.can('contractor:material:view')"
          :to="'/contractor/materials/' + item.passId"
        >
          查看原放行单
        </RouterLink>
      </p>
      <p
        v-for="row in data.outbound"
        :key="row.photoId"
      >
        {{ row.company }} · {{ row.content }} · {{ row.accessories }} · 预计 {{ row.expectedBack }} 返厂，登记不代表放行。
      </p>
      <p v-if="data.completion?.current">
        本轮实停 {{ data.completion.current.minutes }} 分钟 · {{ formatDateTime(data.completion.current.recordedAt) }} 登记
      </p>
      <div
        v-for="(step,index) in data.history?.filter(h => h.record)"
        :key="index"
      >
        <strong>{{ formatDateTime(step.at) }} · {{ step.record?.repairResult === "TEMPORARY" ? "临时处理" : "彻底修复" }}</strong>
        <p>{{ step.record?.part }} · {{ step.record?.mode }} · {{ step.record?.cause }} · {{ step.record?.measure }}</p>
      </div>
      <div
        v-if="data.acceptance?.length"
        class="inspection-line"
      >
        <button
          v-for="p in data.completion?.photos"
          :key="p.id"
          @click="evidence = p.id"
        >
          查完工原件 · {{ p.name }}
        </button>
        <img
          v-if="image.data.value?.base64 && /^image\/(jpeg|png|webp)$/.test(image.data.value.mimeType ?? '')"
          :src="'data:' + image.data.value.mimeType + ';base64,' + image.data.value.base64"
          alt="完工原件"
        >
        <span
          v-if="image.failure.value"
          role="alert"
        >{{ image.failure.value }}</span>
      </div>
      <p
        v-for="row in data.quality"
        :key="row.id"
      >
        {{ row.kind }} · {{ row.title }} · {{ row.result || "待核" }} {{ row.measurement }}
      </p>
      <p
        v-for="row in data.acceptance"
        :key="String(row.completionId) + row.level"
      >
        第 {{ row.roundNumber }} 轮 · {{ row.level }} 级 {{ row.name }} · {{ labels[row.result ?? ""] || "无结论" }} {{ row.opinion }} {{ row.ratings?.join(" / ") }} {{ formatDateTime(row.at) }}
      </p>
      <p
        v-for="link in data.links"
        :key="link.factId"
      >
        <RouterLink
          v-if="link.orderId"
          :to="detailRoute(link.orderId)"
        >
          {{ link.parent ? "原单" : "跟踪单" }} {{ link.docNo }} · {{ link.part }} {{ link.measure }}
        </RouterLink>
      </p>
    </template>
  </section>
</template>

<style scoped>
.execution { border-block: 1px solid #c8cfcf; padding-block: 12px; display: grid; gap: 10px; overflow-wrap: anywhere; }
.execution h2 { margin: 0; font-size: 18px; }
.execution img { max-width: 100%; max-height: 24rem; }
.execution summary { cursor: pointer; font-weight: 600; }
.execution fieldset { min-width: 0; padding: 12px; border: 1px solid #aebaba; }
.execution :is(select,input) { max-width: 100%; }
.execution [aria-pressed=true] { border-color: currentColor; font-weight: 700; }
</style>
