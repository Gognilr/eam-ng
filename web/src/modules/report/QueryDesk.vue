<script setup lang="ts">
import { requireImportWorkbook } from "@/modules/imports/workbook-download";
import { computed, nextTick, onMounted, reactive, ref, watch } from "vue";
import { downloadFile } from "@/api/client";
import { read, write, useWork, type Models } from "../knowledge/work";
const props=defineProps<{range:Models["ReportRange"]}>();
const {run,error,current,lost,busy}=useWork();
const api="/api/v1/report/queries";
const data=ref<Models["ReportQueryResult"]>(),saved=ref<Models["ReportPersonalQuery"][]>([]);
const form=reactive({dataset:"EQUIPMENT",group:"unit",field:"amount",aggregate:"COUNT",filter:"",operator:"eq",expected:"",chart:"TABLE"});
const label=ref(""),role=ref(""),picked=ref<Models["ReportBucket"]>(),attrs=ref<string[]>([]);
const sets:Record<string,string>={EQUIPMENT:"设备",WO:"工单",COMPLIANCE:"检验",OBSERVATION:"巡检记录",ANOMALY:"异常",HAZARD:"隐患",PM_RECORD:"润滑",USAGE:"领退料",COST:"核定费用",COST_LINE:"费用行",ENTRY:"进出记录",MATERIAL:"物资",LDAR:"泄漏检测",TML:"测厚",INTERLOCK:"联锁",ELEC:"电气",CLOSED:"结案",LABOR:"工时",SCORE:"评分",INSP_TASK:"巡检任务",PM_DUE:"预防维护",PM_ITEM:"检修计划"};
const fields:Record<string,string>={equipment:"实物",unit:"装置",owner:"属地",specialty:"专业",domain:"域",state:"状态或执行单位",detail:"明细",amount:"原始量",reference:"编号",day:"日期",class:"分类",criticality:"关键性"};
const all=computed(()=>({...fields,...Object.fromEntries(attrs.value.map(k=>[k,k.slice(5)]))}));
const req=computed(()=>({range:props.range,query:{...form,filter:form.filter||undefined,operator:form.filter?form.operator:undefined,expected:form.filter?form.expected:undefined}}));
const groups=computed(()=>data.value?.groups??[]);
const max=computed(()=>groups.value.reduce((v,g)=>Math.max(v,Math.abs(g.value??0)),1));
const line=computed(()=>groups.value.map((g,i)=>(10+380*i/Math.max(1,groups.value.length-1))+","+(100-90*(g.value??0)/max.value)).join(" "));
const arcs=computed(()=>{
  const sum=groups.value.reduce((v,g)=>v+(g.value??0),0);
  if(sum<=0||groups.value.some(g=>g.value==null||g.value<0))return [];
  let start=0;
  return groups.value.map((g,i)=>{const size=(g.value??0)/sum*100;const item={size,start,label:g.label,color:"hsl(211 45% "+(24+(i*13)%55)+"%)"};start+=size;return item;});
});
let epoch=0;
watch(req,()=>{epoch++;data.value=undefined;picked.value=undefined;},{deep:true});
watch(()=>props.range,()=>{attrs.value=[];});
async function list(){saved.value=await read(api);}
async function query(){
  const old=epoch;data.value=undefined;picked.value=undefined;
  const result=await write<Models["ReportQueryResult"]>(api+"/run",req.value);
  if(!current()||old!==epoch)return;
  data.value=result;attrs.value=result.attributes??[];
}
async function save(){await write(api,{name:label.value,role:role.value||undefined,request:req.value});await list();}
async function open(q:Models["ReportPersonalQuery"]){
  if(!q.request)return;
  Object.assign(form,{filter:"",operator:"eq",expected:""},q.request.query);
  label.value=q.name??"";role.value=q.role??"";
  await nextTick();
  await query();
}
async function excel(){
  const old=epoch;
  await downloadFile(api+"/export","自助查询.xlsx",{signal:new AbortController().signal,stillCurrent:()=>current()&&old===epoch,requestBody:JSON.stringify(req.value),validate:requireImportWorkbook});
}
onMounted(()=>run(list));
</script>
<template>
  <section>
    <h2>自助查询</h2><p
      v-if="error"
      role="alert"
    >
      {{ error }}
    </p>
    <template v-if="current()&&!lost">
      <div class="tools">
        <span>套用查询条件，按当前统计范围重新取数</span><button
          v-for="q in saved"
          :key="q.id"
          :disabled="busy"
          @click="run(()=>open(q))"
        >
          {{ q.name }}
        </button>
      </div>
      <form @submit.prevent="run(query)">
        <label>数据集<select
          v-model="form.dataset"
          @change="attrs=[];form.field='amount';form.group='unit';form.filter=''"
        ><option
          v-for="(name,key) in sets"
          :key="key"
          :value="key"
        >{{ name }}</option></select></label>
        <label>分组<select v-model="form.group"><option
          v-for="(name,key) in all"
          :key="key"
          :value="key"
        >{{ name }}</option></select></label>
        <label>数值<select v-model="form.field"><option value="amount">原始量</option><option
          v-for="attr in attrs"
          :key="attr"
          :value="attr"
        >{{ attr.slice(5) }}</option></select></label>
        <label>汇总<select v-model="form.aggregate"><option
          v-for="(v,k) in {COUNT:'计数',AVG:'平均',SUM:'求和',MIN:'最小',MAX:'最大'}"
          :key="k"
          :value="k"
        >{{ v }}</option></select></label>
        <label>筛选<select v-model="form.filter"><option value="">不限</option><option
          v-for="(name,key) in all"
          :key="key"
          :value="key"
        >{{ name }}</option></select></label>
        <template v-if="form.filter">
          <select
            v-model="form.operator"
            aria-label="比较方式"
          >
            <option
              v-for="(v,k) in {eq:'等于',ne:'不等于',gt:'大于',lt:'小于',ge:'不小于',le:'不大于'}"
              :key="k"
              :value="k"
            >
              {{ v }}
            </option>
          </select>
          <input
            v-model.trim="form.expected"
            aria-label="比较值"
            required
          >
        </template>
        <label>显示<select v-model="form.chart"><option
          v-for="(v,k) in {TABLE:'表格',BAR:'柱图',LINE:'折线',PIE:'饼图'}"
          :key="k"
          :value="k"
        >{{ v }}</option></select></label>
        <button :disabled="busy">
          查询
        </button>
      </form>
      <small>首次查询设备后可选本次范围内的可检索数值参数。缺项单列，不以零补齐。</small>
      <template v-if="data">
        <form @submit.prevent="run(save)">
          <label>查询名称<input
            v-model.trim="label"
            required
          ></label><label>分享角色 ID（可选）<input v-model.trim="role"></label>
          <button :disabled="busy">
            保存条件
          </button><button
            type="button"
            :disabled="busy"
            @click="run(excel)"
          >
            导出 Excel
          </button>
        </form>
        <svg
          v-if="form.chart==='LINE'&&groups.every(g=>g.value!=null)"
          viewBox="0 0 400 200"
          width="100%"
          height="200"
        ><polyline
          :points="line"
          fill="none"
          stroke="#225389"
          stroke-width="2"
        /></svg>
        <svg
          v-if="form.chart==='PIE'&&arcs.length"
          viewBox="0 0 100 100"
          width="180"
          height="180"
        >
          <circle
            v-for="arc in arcs"
            :key="arc.label"
            cx="50"
            cy="50"
            r="25"
            stroke-width="50"
            fill="none"
            pathLength="100"
            :stroke-dasharray="arc.size+' 100'"
            :stroke-dashoffset="-arc.start"
            :stroke="arc.color"
          ><title>{{ arc.label }}</title></circle>
        </svg>
        <table>
          <thead><tr><th>分组</th><th>汇总值</th><th>原件数</th><th>缺项</th></tr></thead>
          <tbody>
            <tr
              v-for="g in groups"
              :key="g.label"
            >
              <td>{{ g.label }}</td><td>
                <button @click="picked=g">
                  {{ g.value??"缺依据" }}
                </button>
                <span
                  v-if="form.chart==='BAR'&&g.value!=null"
                  class="bar"
                  :style="{width:Math.abs(g.value)/max*100+'%'}"
                />
              </td><td>{{ g.rows }}</td><td>{{ g.missing }}</td>
            </tr>
          </tbody>
        </table>
        <p v-if="!groups.length">
          没有可读的匹配明细。
        </p>
        <p
          v-for="id in picked?.sources"
          :key="id"
        >
          {{ data.sources?.[id]?.reference }} · {{ id }} · {{ data.sources?.[id]?.occurred }}
        </p>
      </template>
    </template>
  </section>
</template>
