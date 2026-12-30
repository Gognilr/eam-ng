<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { read, useWork, type Models } from "../knowledge/work";
const {run,current,busy,error}=useWork();
const project=ref<Models["ProjectView"]>();
const pending=ref("");
async function costs(id:string){
  project.value=undefined;
  pending.value=id;
  const snapshot=props.report;
  const detail=await read<Models["ProjectView"]>("/api/v1/project/projects/"+encodeURIComponent(id));
  if(current()&&snapshot===props.report&&pending.value===id)project.value=detail;
}
const props=defineProps<{ report:Models["ReportEdition"], selected?:string, monthly?:boolean }>();
const code=ref(props.selected??"");
const word=ref("");
watch(()=>[props.report,props.selected],()=>{code.value=props.selected??"";word.value="";project.value=undefined;pending.value="";});
const metric=computed(()=>props.report.indicators?.find(i=>i.metric?.code===code.value)?.metric);
const rows=computed(()=>{
  const sources=props.report.sources??{};
  const items=metric.value ? (metric.value.contributions??[]).map(c=>({key:c.source??"",line:c})):
    Object.keys(sources).map(key=>({key,line:undefined}));
  return items.flatMap(item => {
    const f = sources[item.key];
    if (!f || ![f.kind, f.id, f.equipment, f.reference, f.detail, f.state].join(" ").includes(word.value)) return [];
    return [{ ...item, f }];
  });
});
function route(f:Models["TrialFact"]){
  const k=f.kind??"";
  if(["WO","FAILURE","RESPONSE","FINISH","REWORK","CLOSED","LABOR","SCORE","CLOSED_REWORK","TIMELY_RESPONSE","TIMELY_FINISH"].includes(k))return "/maint/work-orders/"+f.id;
  if(["COST","PART","USAGE","RETURN","WO_ACTION","WAIT","DOWNTIME","ROUND","COST_LINE"].includes(k))return "/maint/work-orders/"+f.parent;
  if(["HAZARD","HAZARD_DUE"].includes(k))return "/hazard/hazards/"+f.id;
  if(k==="PROJECT")return "/project/projects/"+f.id;
  if(k==="COMPLIANCE")return "/specialty/"+f.id;
  if(["ELEC","LDAR_REPAIR"].includes(k))return "/specialty/records/"+f.parent;
  if(["LDAR","TML","INTERLOCK"].includes(k))return "/specialty/records/"+f.id;
  if(["MATERIAL","INBOUND","OUTBOUND","RETURNED","EXTERNAL_REPAIR"].includes(k))return "/contractor/materials/"+f.parent;
  if(["ENTRY","VISITOR","PRESENCE"].includes(k))return "/contractor/entries/"+f.parent;
  if(k==="PM_ITEM"||k==="PM_DUE")return "/pm/"+(k==="PM_ITEM"?"item":"due")+"/"+f.id;
  if(f.equipment)return "/asset/equipments/"+f.equipment;
  return "";
}
</script>
<template>
  <section v-if="current()">
    <header><h2>{{ monthly?"月报版本依据":"指标与原件" }}</h2><span>{{ report.edition }} · 截止 {{ report.cutoff }}</span></header>
    <div
      v-if="report.indicators?.length"
      class="scroll"
    >
      <table>
        <thead><tr><th>指标</th><th>值</th><th>分子 / 分母</th><th>目标</th><th>口径与状态</th></tr></thead>
        <tbody>
          <tr
            v-for="i in report.indicators"
            :key="i.metric?.code"
            :class="{warn:i.missed}"
          >
            <td>{{ i.metric?.name }}<br><small>{{ i.metric?.code }}</small></td>
            <td>
              <button
                :aria-pressed="code===i.metric?.code"
                @click="code=i.metric?.code??''"
              >
                {{ i.metric?.value??"待核" }} {{ i.metric?.unit }}
              </button>
            </td>
            <td>{{ i.metric?.contributions?.length? (i.metric.numerator??"缺") + " / " + (i.metric.denominator??"缺"):"—" }}</td>
            <td>{{ i.target?.value??"未设" }} {{ i.missed?"未达标":"" }}</td>
            <td>{{ i.metric?.formula }} · {{ i.metric?.note }} {{ i.verified?"":"仅供核对" }}</td>
          </tr>
        </tbody>
      </table>
    </div>
    <div class="tools">
      <strong>{{ metric?.name??"全部依据" }}</strong><button @click="code=''">
        全部原件
      </button>
      <input
        v-model.trim="word"
        aria-label="筛选原件"
        placeholder="实物、原单、状态、执行单位"
      >
    </div>
    <div
      v-if="rows.length"
      class="scroll"
    >
      <table>
        <thead><tr><th>来源及编号</th><th>状态与明细</th><th>实物 / 关联</th><th>发生 / 入库</th><th>原始量</th><th>贡献</th><th>现单</th></tr></thead>
        <tbody>
          <tr
            v-for="r in rows"
            :key="r.key"
          >
            <td>{{ r.f.reference }}<br><small>{{ r.key }}</small></td><td>{{ r.f.state }} · {{ r.f.detail }}</td>
            <td>{{ r.f.equipment }}<br>{{ r.f.parent }}</td><td>{{ r.f.occurred }}<br>{{ r.f.received }}</td><td>{{ r.f.amount??"—" }}</td>
            <td>{{ r.line?.numerator??"—" }} / {{ r.line?.denominator??"—" }} {{ r.line?.reason }}</td>
            <td>
              <button
                v-if="r.f.kind==='PROJECT'&&r.f.id"
                :disabled="busy"
                @click="run(()=>costs(r.f.id!))"
              >
                费用对账
              </button>
              <router-link
                v-if="route(r.f)"
                :to="route(r.f)"
              >
                当前状态
              </router-link>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
    <p v-else>
      没有可核实的贡献明细。
    </p>
    <p
      v-if="error"
      role="alert"
    >
      {{ error }}
    </p>
    <section v-if="current()&&project">
      <header>
        <h3>当前工程费用 · {{ project.file?.number }}</h3><button @click="project=undefined">
          关闭
        </button>
      </header>
      <p>预算 {{ project.expenses?.budget??"待核" }}　实际 {{ project.expenses?.complete?project.expenses?.actual??"待核":"待核" }}　排重试算 {{ project.expenses?.trial??"待核" }}</p>
      <div class="scroll">
        <table>
          <thead><tr><th>来源</th><th>依据</th><th>金额</th><th>工单</th></tr></thead>
          <tbody>
            <tr
              v-for="l in project.expenses?.lines"
              :key="l.id"
            >
              <td>{{ l.kind }}</td><td>{{ l.reference }}</td><td>{{ l.amount??"待核" }}</td>
              <td>
                <router-link
                  v-if="l.order"
                  :to="'/maint/work-orders/'+l.order"
                >
                  查看现单
                </router-link>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </section>
    <p
      v-for="m in report.manual"
      :key="m.id"
    >
      {{ m.input?.kind }} · v{{ m.version }} · {{ m.input?.reason }}
    </p>
    <small
      v-for="reason in report.exclusions"
      :key="reason"
    >{{ reason }}</small>
  </section>
  <p
    v-else
    role="alert"
  >
    {{ error||"当前授权已变化，请重新进入。" }}
  </p>
</template>
