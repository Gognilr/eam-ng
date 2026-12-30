<script setup lang="ts">
import { computed, reactive, ref, watch } from "vue";
import { rawRequest } from "@/api/client";
import type { components } from "@/api/generated/schema";
import { errorMessage } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";

type Model = components["schemas"];
type Trial = Model["Calculation"];
type Fact = Model["TrialFact"];
type Metric = Model["TrialMetric"];
const auth = useAuthStore();
const filters = reactive({ month: new Intl.DateTimeFormat("sv-SE", { timeZone: "Asia/Shanghai" }).format(new Date()).slice(0,7),
  owner: "", unit: "", specialty: "", domain: "", equipment: "" });
const data = ref<Trial>();
const busy = ref(false);
const message = ref("");
const selected = ref("");
const family = ref("");
const text = ref("");
const manual = reactive({ kind: "INST_USAGE_RATE", numerator: "", denominator: "", reason: "" });
const samples = reactive<Record<string,string>>({});
const sampleCodes = ["EQ_GOOD_RATE_NEW","EQ_GOOD_RATE_OLD","LEAK_RATE_STATIC","LEAK_RATE_DYNAMIC"];
const metric = computed(() => data.value?.metrics?.find(m => m.code === selected.value));
const evidence = computed(() => {
  const source = data.value?.sources ?? {};
  const parts = metric.value?.contributions;
  return (parts ? parts.map(p => ({ fact: source[p.source ?? ""], line: p })) :
    Object.values(source).map(fact => ({ fact, line: undefined }))).filter(row => row.fact &&
      (!family.value || family.value === row.fact.kind) &&
      [row.fact.reference,row.fact.id,row.fact.equipment,row.fact.parent].join(" ").toLowerCase().includes(text.value.trim().toLowerCase()));
});
const names: Record<string,string> = {
  EQUIPMENT:"设备",SEAL:"密封点",INSTALL:"安装段",RUN:"启停",RUNTIME:"运行日",WO:"工单",FAILURE:"故障标记",
  REWORK:"返修",RESPONSE:"响应",FINISH:"完工",PART:"用料",RETURN:"退料",ROUND:"验收",DOWNTIME:"设备停机",
  COST:"末次完工费用",WO_ACTION:"工单动作",WAIT:"暂停",OBSERVATION:"巡检观察",LEAK:"泄漏",INSP_TASK:"巡检任务",ASSESSMENT:"漏检判定",ANOMALY:"异常",
  PM_ITEM:"计划项",PM_DUE:"维护到期",PM_RECORD:"润滑",COMPLIANCE:"检验",MANUAL:"补录"
};
const categories = computed(() => [...new Set(Object.values(data.value?.sources ?? {}).map(f => f.kind ?? ""))]);
const scopeReady = computed(() => !!(filters.owner && filters.specialty && filters.domain && !filters.equipment && !filters.unit));
const example = reactive({ points:"", occurrences:"", distinct:"", hours:"", orders:"", incidents:"", minutes:"", union:"" });
function ratio(top:string,base:string,multiplier=1) {
  const n=Number(top), d=Number(base);
  return String(top).length && n>=0 && d>0 ? (n*multiplier/d).toFixed(3) : "—";
}
const current = computed(() => data.value?.manual?.find(m => m.input?.kind === manual.kind));
let epoch = 0;
let saved = "";
let op = "";
function clear() {
  epoch++; data.value = undefined; busy.value = false; message.value = "";
  selected.value = ""; family.value=""; text.value="";
  for (const k of Object.keys(samples)) delete samples[k];
}
watch([filters, () => auth.user], () => {
  clear(); manual.numerator = ""; manual.denominator = ""; manual.reason = ""; saved = "";
}, {deep:true});
async function calculate() {
  clear();
  const local = epoch;
  const q = new URLSearchParams();
  Object.entries(filters).forEach(([k,v]) => { if (v.trim()) q.set(k, k === "month" ? v+"-01" : v.trim()); });
  busy.value = true;
  try {
    const next = await rawRequest<Trial>("/api/v1/reports/trial?"+q, {method:"GET",cache:"no-store"});
    if (local === epoch) data.value = next;
  } catch(e) { if (local === epoch) message.value = errorMessage(e); }
  finally { if(local === epoch) busy.value=false; }
}
async function submit() {
  if (!scopeReady.value || busy.value || !data.value) return;
  const local = epoch;
  const note = manual.kind === "TWO_RATES_NOTE";
  const body = JSON.stringify({month: filters.month+"-01",owner:filters.owner,specialty:filters.specialty,domain:filters.domain,
    kind:manual.kind, numerator:note?null:Number(manual.numerator),denominator:note?null:Number(manual.denominator),
    reason:manual.reason.trim(),version:current.value?.version ?? 0});
  if (body !== saved) { saved=body; op=crypto.randomUUID(); }
  busy.value = true; message.value="";
  try {
    await rawRequest("/api/v1/reports/manual-fill",{method:"POST",headers:{"Content-Type":"application/json"},
      body:JSON.stringify({...JSON.parse(body),operation:op})});
    if (local === epoch) { saved=""; manual.reason=""; await calculate(); }
  } catch(e) { if(local===epoch){data.value=undefined;message.value=errorMessage(e);} }
  finally { if(local===epoch) busy.value=false; }
}
function select(m?:Metric) { selected.value=m?.code ?? ""; family.value=""; text.value=""; }
function diff(m:Metric) {
  const n=samples[m.code ?? ""];
  return n && m.value!=null && m.numerator!=null ? Number(n)-m.numerator : "—";
}
function path(f:Fact) {
  if(f.kind==="COMPLIANCE") return "/specialty/"+f.id;
  if(f.kind==="WO") return "/maint/work-orders/"+f.id;
  if(["WO_ACTION","PART","ROUND","COST","WAIT","RETURN","DOWNTIME"].includes(f.kind??"")&&f.parent) return "/maint/work-orders/"+f.parent;
  if(f.kind==="PM_ITEM") return "/pm/item/"+f.id;
  if(f.kind==="PM_DUE") return "/pm/due/"+f.id;
  return "";
}
function windowPrint() { window.print(); }
function exportRows() {
  const header=["试算版","截止","指标","来源","原件编号","实物","关联","发生","入库","状态","原始量","分子","分母","说明"];
  const rows=evidence.value.map(({fact:f,line:p}) => [data.value?.edition,data.value?.cutoff,selected.value,f?.kind,f?.id,
    f?.equipment,f?.parent,f?.occurred,f?.received,f?.state,f?.amount,p?.numerator,p?.denominator,p?.reason]);
  const csv=[header,...rows].map(row=>row.map(v=>'"'+String(v??"").replace(/^[=+@\-\t\r]/,"'$&").replaceAll('"','""')+'"').join(",")).join("\r\n");
  const url=URL.createObjectURL(new Blob(["\ufeff",csv],{type:"text/csv;charset=utf-8"}));
  const link=document.createElement("a");link.href=url;link.download=filters.month+"-试算明细.csv";link.click();
  URL.revokeObjectURL(url);
}
</script>
<template>
  <main class="trial">
    <header>
      <h1>设备月度试算</h1>
      <router-link to="/report/manage">
        报表、月报与自助查询
      </router-link>
      <router-link
        v-if="auth.can('report:dashboard:view')"
        to="/report/dashboard"
      >
        管理看板
      </router-link><span>仅用于复算 · 未发布</span>
    </header>
    <form @submit.prevent="calculate">
      <label>统计月<input
        v-model="filters.month"
        type="month"
        required
      ></label>
      <label>属地组织<input
        v-model.trim="filters.owner"
        placeholder="组织 ID"
      ></label>
      <label>装置<input
        v-model.trim="filters.unit"
        placeholder="装置 ID"
      ></label>
      <label>专业<input
        v-model.trim="filters.specialty"
        placeholder="专业编码"
      ></label>
      <label>资产域<input
        v-model.trim="filters.domain"
        placeholder="域编码"
      ></label>
      <label>单台追溯<input
        v-model.trim="filters.equipment"
        placeholder="实物 ID"
      ></label>
      <button :disabled="busy">
        按当前范围试算
      </button>
    </form>
    <p v-if="busy">
      正在读取原件…
    </p><p
      v-if="message"
      role="alert"
    >
      {{ message }}
    </p>
    <template v-if="data">
      <p>{{ data.edition }} · 截止 {{ data.cutoff }} · 厂区时间</p>
      <p
        v-for="n in data.exclusions"
        :key="n"
      >
        {{ n }}
      </p>
      <div class="grid">
        <section>
          <h2>指标与依据</h2>
          <div class="scroll">
            <table>
              <thead><tr><th>指标</th><th>分子</th><th>分母</th><th>试算值</th><th>口径</th></tr></thead>
              <tbody>
                <tr
                  v-for="m in data.metrics"
                  :key="m.code"
                  :class="{chosen:m.code===selected}"
                >
                  <td>
                    <button @click="select(m)">
                      {{ m.name }}
                    </button>
                  </td>
                  <td>{{ m.contributions?.length?m.numerator:"—" }}</td><td>{{ m.contributions?.length?m.denominator:"—" }}</td>
                  <td>
                    <button @click="select(m)">
                      {{ m.value==null?"—":m.value+(m.unit??"") }}
                    </button>
                  </td><td>{{ m.formula }} · {{ m.note }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </section>
        <section>
          <h2>{{ metric?.name ?? "全部原件" }} · {{ evidence.length }} 行</h2>
          <div class="bar">
            <button @click="select()">
              全部来源
            </button>
            <select
              v-model="family"
              aria-label="原件类型"
            >
              <option value="">
                所有类型
              </option>
              <option
                v-for="k in categories"
                :key="k"
                :value="k"
              >
                {{ names[k]??k }}
              </option>
            </select>
            <input
              v-model="text"
              placeholder="实物、源号或关联号"
              aria-label="明细检索"
            >
            <button @click="exportRows">
              导出当前明细
            </button><button @click="windowPrint">
              打印
            </button>
          </div>
          <div class="scroll">
            <table>
              <thead><tr><th>来源与编号</th><th>发生 / 入库</th><th>状态与依据</th><th>贡献</th></tr></thead>
              <tbody>
                <tr
                  v-for="({fact:f,line:p},i) in evidence"
                  :key="i"
                >
                  <td>
                    <RouterLink
                      v-if="f && path(f)"
                      :to="path(f)"
                      target="_blank"
                    >
                      {{ names[f.kind??''] }} · {{ f.reference }}
                    </RouterLink>
                    <span v-else>{{ names[f?.kind??''] }} · {{ f?.reference }}</span>
                    <details><summary>追溯编号</summary>来源 {{ f?.id }}<br>实物 {{ f?.equipment }}<br>关联 {{ f?.parent }}<br>属地 {{ f?.owner }} · {{ f?.specialty }} · {{ f?.domain }}</details>
                  </td>
                  <td>{{ f?.occurred }}<br>{{ f?.received }}</td><td>{{ f?.state }} {{ f?.detail }} · {{ f?.amount??"—" }}</td>
                  <td>{{ p?.numerator??"—" }} / {{ p?.denominator??"—" }}<br>{{ p?.reason }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </section>
      </div>
      <h2>两率差异 · 虚构手算样本，仅本页保留</h2>
      <form>
        <label
          v-for="m in data.metrics?.filter(v=>sampleCodes.includes(v.code??''))"
          :key="m.code"
        >
          {{ m.name }} · 自动分子 {{ m.value==null?"—":m.numerator }} · 差额 {{ diff(m) }}
          <input
            v-model="samples[m.code??'']"
            type="number"
            min="0"
            placeholder="手算分子"
          ></label>
      </form>
      <details>
        <summary>虚构样本复算 · 不读取或写入业务数据</summary>
        <form @submit.prevent>
          <label>静密封点总数<input
            v-model="example.points"
            type="number"
            min="0"
          ></label>
          <label>累计观察点次<input
            v-model="example.occurrences"
            type="number"
            min="0"
          ></label>
          <label>有确切点号的唯一点<input
            v-model="example.distinct"
            type="number"
            min="0"
          ></label>
          观察累计 {{ ratio(example.occurrences,example.points,1000) }} ‰　按点候选 {{ ratio(example.distinct,example.points,1000) }} ‰
        </form>
        <form @submit.prevent>
          <label>运行小时<input
            v-model="example.hours"
            type="number"
            min="0"
          ></label>
          <label>专业工单数<input
            v-model="example.orders"
            type="number"
            min="0"
          ></label>
          <label>虚构事件数<input
            v-model="example.incidents"
            type="number"
            min="0"
          ></label>
          <label>逐单停机分钟合计<input
            v-model="example.minutes"
            type="number"
            min="0"
          ></label>
          <label>合并区间分钟<input
            v-model="example.union"
            type="number"
            min="0"
          ></label>
        </form>
        <p>按单间隔 {{ ratio(example.hours,example.orders) }} 小时，平均停机 {{ ratio(example.minutes,example.orders) }} 分钟。</p>
        <p>按事件候选间隔 {{ ratio(example.hours,example.incidents) }} 小时，平均停机 {{ ratio(example.union,example.incidents) }} 分钟。</p>
      </details>
      <h2>单位月度补录</h2>
      <p v-if="!scopeReady">
        指定属地、专业和资产域，清空单台与装置筛选，再试算可查补录。
      </p>
      <template v-else>
        <p
          v-for="v in data.manual"
          :key="v.id"
        >
          第 {{ v.version }} 版 · {{ v.input?.kind }} · {{ v.input?.reason }} · {{ v.recorded }} {{ v.locked?"已锁定":"" }}
        </p>
        <form
          v-if="auth.can('report:manual:fill')"
          @submit.prevent="submit"
        >
          <select
            v-model="manual.kind"
            aria-label="补录类型"
          >
            <option value="INST_USAGE_RATE">
              仪表使用
            </option><option value="INST_CONTROL_RATE">
              回路控制
            </option><option value="TWO_RATES_NOTE">
              两率说明
            </option>
          </select>
          <template v-if="manual.kind!=='TWO_RATES_NOTE'">
            <label>投用 / 自动<input
              v-model="manual.numerator"
              required
              type="number"
              min="0"
            ></label>
            <label>在册 / 总数<input
              v-model="manual.denominator"
              required
              type="number"
              min="0"
            ></label>
          </template>
          <label>补录依据<input
            v-model="manual.reason"
            maxlength="500"
            required
          ></label>
          <button :disabled="busy||current?.locked">
            保存新版本
          </button>
        </form>
      </template>
    </template>
  </main>
</template>
<style scoped>
.trial{padding:20px;font-size:14px}header,form,.bar{display:flex;align-items:center;gap:12px;flex-wrap:wrap}
form{align-items:end;padding:12px 0;border-top:1px solid #aebfca}
label{display:grid;gap:5px}input,button,select{padding:6px 9px;border:1px solid #aebfca;background:white;color:inherit}
h1{font-size:22px}h2{font-size:16px}button,summary{cursor:pointer}td button{border:none;background:transparent;text-align:left;text-decoration:underline}
.grid{display:grid;grid-template-columns:minmax(0,5fr) minmax(0,6fr);gap:18px}.scroll{max-height:54vh;overflow:auto}
table{border-collapse:collapse;width:100%;font-variant-numeric:tabular-nums}td,th{padding:8px;text-align:left;border-bottom:1px solid #d9e2ea;overflow-wrap:anywhere}
th{background:#eff3f6;position:sticky;top:0;white-space:nowrap}.chosen{background:#e3eef7}[role=alert]{color:#a12d20}
@media(max-width:1050px){.grid{display:block}}@media print{.grid{display:block}.scroll{max-height:none;overflow:visible}form,.bar{display:none}}
</style>
