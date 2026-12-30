<script setup lang="ts">
import { requireImportWorkbook, requirePdfArchive, requireWordArchive } from "@/modules/imports/workbook-download";
import { computed, onMounted, reactive, ref, watch } from "vue";
import { useRoute } from "vue-router";
import { downloadFile } from "@/api/client";
import { useWork, read, write, type Models } from "../knowledge/work";
import EvidenceTable from "./EvidenceTable.vue";
import QueryDesk from "./QueryDesk.vue";
import "./report.css";
const api="/api/v1/report/";
const {auth,busy,current,error,lost,run}=useWork(),route=useRoute();
const catalog=ref<Models["ReportLanding"]>(),report=ref<Models["ReportEdition"]>();
const month=ref<Models["ReportMonthlyVersion"]>(),months=ref<Models["ReportReportRef"][]>([]);
const day=new Intl.DateTimeFormat("sv-SE",{timeZone:"Asia/Shanghai"}).format(new Date());
const form=reactive({month:day.slice(0,7),owner:"",unit:"",specialty:"",domain:"",equipment:""});
const range=computed<Models["ReportRange"]>(()=>({month:form.month+"-01",owner:form.owner||undefined,unit:form.unit||undefined,
  specialty:form.specialty||undefined,domain:form.domain||undefined,equipment:form.equipment||undefined}));
const section=ref("报表"),code=ref("kpis"),kind=ref("EQUIPMENT");
const can=(key:string)=>catalog.value?.availableActions?.includes(key);
const target=reactive({code:"",direction:"HIGHER",value:""});
const selected=computed(()=>report.value?.indicators?.find(i=>i.metric?.code===target.code));
const definitions=computed(()=> {
  const all=new Map<string,Models["ReportDefinition"]>();
  for(const item of report.value?.indicators??[]){
    const metric=item.metric;
    if(metric?.code&&!metric.code.includes("/"))all.set(metric.code,{code:metric.code,label:metric.name??metric.code,
      enabled:true,note:"",position:0,version:0});
  }
  for(const saved of catalog.value?.definitions??[])if(saved.code)all.set(saved.code,saved);
  return [...all.values()];
});
const edit=ref<Models["ReportDefinition"]>();
function selectDefinition(event:Event){
  const value=definitions.value.find(v=>v.code===(event.target as HTMLSelectElement).value);
  edit.value=value?{...value}:undefined;
}
async function saveDefinition(){
  if(!edit.value)return;
  await write(api+"kpi-definitions",edit.value);
  catalog.value=await read(api+"catalog");
  edit.value=undefined;
  await refresh();
}
const draft=reactive({analysis:"",suggestions:""});
const paths=api+"monthly-reports";
const states:Record<string,string>={DRAFT:"草稿",APPROVED:"已审核",PENDING_REVIEW:"审核中",PUBLISHED:"已发布"};
const actions:Record<string,string>={save:"保存人工章节",regenerate:"重算自动章节",submit:"提交审核",publish:"冻结并发布",word:"归档 Word",pdf:"归档 PDF"};
const types:Record<string,string>={EQUIPMENT:"设备管理",HAZARD:"隐患治理",CONTRACTOR_PERF:"运保考核"};
let epoch=0;
watch([range,code,section],()=>{epoch++;report.value=undefined;month.value=undefined;target.code="";},{flush:"sync"});
async function refresh(){
  const old=epoch;
  report.value=undefined;
  const data=await write<Models["ReportEdition"]>(api+"reports/"+code.value,range.value);
  if(current()&&old===epoch)report.value=data;
}
async function saveTarget(){
  const [key,executor]=target.code.split("/");
  await write(api+"kpi-targets",{code:key,scope:range.value,executor,year:Number(form.month.slice(0,4)),direction:target.direction,
    value:target.value===""?null:Number(target.value),version:selected.value?.target?.version??0});
  await refresh();
}
function display(v:Models["ReportMonthlyVersion"]){
  if(!current())return;
  month.value=v;draft.analysis=v.basis?.analysis??"";draft.suggestions=v.basis?.suggestions??"";
}
async function list(){months.value=await read(paths);}
async function open(id:string){
  month.value=undefined;
  display(await read(paths+"/"+id));
}
async function generate(){
  month.value=undefined;
  display(await write(paths,{range:range.value,kind:kind.value}));
  await list();
}
async function step(action:string){
  const m=month.value;if(!m)return;
  if(action==="pdf"||action==="word"){
    await downloadFile(paths+"/"+m.id+"/archive/"+action,m.number+"."+(action==="pdf"?"pdf":"docx"),{
      signal:new AbortController().signal,stillCurrent:()=>current()&&month.value?.id===m.id&&month.value?.version===m.version,
      validate:action==="pdf"?requirePdfArchive:requireWordArchive});
    return;
  }
  month.value=undefined;
  display(await write(paths+"/"+m.id+"/actions/"+action,{version:m.version,...draft}));
  await list();
}
function exportSheet(){
  const old=epoch;
  return downloadFile(api+"reports/"+code.value+"/export",code.value+"-"+form.month+".xlsx",{
    signal:new AbortController().signal,stillCurrent:()=>current()&&old===epoch,requestBody:JSON.stringify(range.value),validate:requireImportWorkbook});
}
async function init(){
  catalog.value=await read(api+"catalog");
  if(route.params.id){section.value="月报";await list();await open(String(route.params.id));}
  else await refresh();
}
onMounted(()=>run(init));
watch(()=>route.params.id,()=>run(init));
</script>
<template>
  <main class="report-desk">
    <header>
      <h1>报表与月报</h1><router-link to="/report">
        补录与手算对账
      </router-link>
      <router-link
        v-if="auth.can('report:dashboard:view')"
        to="/report/dashboard"
      >
        管理看板
      </router-link>
    </header>
    <p
      v-if="error"
      role="alert"
    >
      {{ error }}
    </p>
    <template v-if="current()&&!lost&&catalog">
      <nav>
        <button
          :disabled="busy"
          :aria-pressed="section==='报表'"
          @click="section='报表';run(refresh)"
        >
          统计报表
        </button>
        <button
          v-if="can('monthly:view')"
          :disabled="busy"
          :aria-pressed="section==='月报'"
          @click="section='月报';run(list)"
        >
          月报
        </button>
        <button
          v-if="can('query:use')"
          :disabled="busy"
          :aria-pressed="section==='自助'"
          @click="section='自助'"
        >
          自助查询
        </button>
      </nav>
      <section>
        <div class="tools">
          <label>统计月<input
            v-model="form.month"
            type="month"
            :max="day.slice(0,7)"
          ></label>
          <label>属地 ID<input v-model.trim="form.owner"></label>
          <label>专业<input v-model.trim="form.specialty"></label><label>资产域<input v-model.trim="form.domain"></label>
          <label>装置 ID<input v-model.trim="form.unit"></label><label>设备 ID<input v-model.trim="form.equipment"></label>
        </div>
        <form
          v-if="section==='报表'"
          @submit.prevent="run(refresh)"
        >
          <label>报表<select v-model="code"><option value="kpis">指标总览</option><option
            v-for="s in catalog.sheets"
            :key="s.code"
            :value="s.code"
          >{{ s.name }}</option></select></label>
          <button :disabled="busy">
            读取明细
          </button><button
            type="button"
            :disabled="busy||!report"
            @click="run(exportSheet)"
          >
            按当前范围重新取数并导出 Excel
          </button>
        </form>
        <form
          v-if="section==='月报'&&can('monthly:edit')"
          @submit.prevent="run(generate)"
        >
          <label>类型<select v-model="kind"><option
            v-for="(name,k) in types"
            :key="k"
            :value="k"
          >{{ name }}</option></select></label>
          <button :disabled="busy||!form.owner||!form.specialty||!form.domain||!!form.unit||!!form.equipment||form.month>=day.slice(0,7)">
            生成或回读上月及以前草稿
          </button>
          <small>按属地、专业、资产域整月编制。装置和设备留空。补录截止日为每月 {{ catalog.deadline }} 日。</small>
        </form>
      </section>
      <section v-if="section==='月报'">
        <header>
          <h2>月报目录</h2><button
            :disabled="busy"
            @click="run(list)"
          >
            刷新
          </button>
        </header>
        <div class="tools">
          <button
            v-for="m in months"
            :key="m.id"
            :disabled="busy"
            @click="run(()=>open(m.id!))"
          >
            {{ m.month }} · {{ types[m.kind??''] }} · {{ states[m.status??''] }} · v{{ m.version }}
          </button>
        </div>
        <template v-if="month">
          <h2>{{ month.number }} · {{ types[month.kind??''] }} · {{ states[month.status??''] }} · v{{ month.version }}</h2>
          <small>版本摘要 {{ month.fingerprint }}</small>
          <p
            v-if="month.changed"
            class="warn"
          >
            原始依据已变化。下方仍为该版本，重算后须重新审核。
          </p>
          <details
            v-if="month.basis?.unresolved?.length"
            open
          >
            <summary>仍需核实，暂不可发布</summary>
            <p
              v-for="note in month.basis.unresolved"
              :key="note"
            >
              {{ note }}
            </p>
          </details>
          <label>重大故障和事件分析<textarea
            v-model="draft.analysis"
            :readonly="!month.availableActions?.includes('save')"
            rows="3"
            maxlength="5000"
          /></label>
          <label>问题与建议<textarea
            v-model="draft.suggestions"
            :readonly="!month.availableActions?.includes('save')"
            rows="3"
            maxlength="5000"
          /></label>
          <div class="tools">
            <button
              v-for="action in month.availableActions"
              :key="action"
              :disabled="busy"
              @click="run(()=>step(action))"
            >
              {{ actions[action] }}
            </button>
            <router-link to="/approval/todo">
              审批工作台
            </router-link>
          </div>
        </template>
      </section>
      <section v-if="report&&can('config:edit')&&code==='kpis'">
        <details>
          <summary>指标展示与版本</summary>
          <label>指标<select
            :value="edit?.code??''"
            @change="selectDefinition"
          >
            <option value="">请选择</option><option
              v-for="value in definitions"
              :key="value.code"
              :value="value.code"
            >{{ value.label }} · {{ value.enabled?"启用":"停用" }}</option>
          </select></label>
          <form
            v-if="edit"
            @submit.prevent="run(saveDefinition)"
          >
            <label>名称<input
              v-model.trim="edit.label"
              required
              maxlength="100"
            ></label>
            <label>补充说明<input
              v-model.trim="edit.note"
              maxlength="500"
            ></label>
            <label>排序<input
              v-model.number="edit.position"
              type="number"
              step="1"
              required
            ></label>
            <label><input
              v-model="edit.enabled"
              type="checkbox"
            >启用</label>
            <button :disabled="busy">
              保存下一版
            </button><small>当前 v{{ edit.version }}。公式由系统统一维护。</small>
          </form>
        </details>
      </section>
      <section v-if="report&&can('target:edit')&&(code==='kpis'||code==='exec-unit-perf')">
        <small>按 {{ form.unit||'全部装置' }} · {{ form.specialty||'全部专业' }} 设置，执行单位分项单独生效。按模板导入用于全厂年度目标。</small>
        <form @submit.prevent="run(saveTarget)">
          <label>{{ form.month.slice(0,4) }} 年目标<select
            v-model="target.code"
            required
          ><option value="">选择指标</option>
            <option
              v-for="r in report.indicators?.filter(i=>!i.metric?.code?.startsWith('NET_USAGE/'))"
              :key="r.metric?.code"
              :value="r.metric?.code"
            >{{ r.metric?.name }}</option></select></label>
          <select
            v-model="target.direction"
            aria-label="达标方向"
          >
            <option value="HIGHER">
              不低于
            </option><option value="LOWER">
              不高于
            </option>
          </select>
          <label>目标值（留空取消）<input
            v-model="target.value"
            type="number"
            min="0"
            step="any"
          ></label>
          <span>参考 {{ catalog.suggestions?.[target.code]??"未设" }} · 当前 v{{ selected?.target?.version??0 }}</span>
          <button :disabled="busy">
            登记年度目标
          </button>
          <router-link to="/imports">
            按模板导入
          </router-link>
        </form>
      </section>
      <EvidenceTable
        v-if="report"
        :report="report"
      />
      <EvidenceTable
        v-if="month?.basis?.edition"
        :report="month.basis.edition"
        monthly
      />
      <QueryDesk
        v-if="section==='自助'"
        :range="range"
      />
    </template>
  </main>
</template>
