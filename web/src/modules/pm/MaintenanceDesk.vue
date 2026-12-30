<script setup lang="ts">
import { computed, reactive, ref, watch } from "vue";
import { useRoute } from "vue-router";
import { client, downloadFile, rawRequest, unwrap } from "@/api/client";
import { useAuthStore } from "@/app/stores/auth";
import type { components } from "@/api/generated/schema";
import { ApiError, errorMessage, httpStatus } from "@/api/problem";
import PlanningChart from "./PlanningChart.vue";
import DetailFields from "./DetailFields.vue";
import WorkFields from "./WorkFields.vue";

type M = components["schemas"];
type Row = M["PmView"];
type Work = M["PmWork"];
type Item = M["PmItem"];
type Line = {item:Item; estimate:Work};
type Use = {oil:{grade:string;unit:string};quantity:number;oilId:string;onTime:boolean};
const route=useRoute();
const auth=useAuthStore();
const tabs=[
  ["DUE","到期与去向","due"],["BACKLOG","停机待办","backlog"],["PLAN","检修计划","plan"],["PLAN_CHANGE","变更记录","plan"],
  ["CAPACITY","日负荷","plan"],["PROC","检修规程","proc"],["STANDARD","维护标准","std"],["APPLICATION","设备应用","std"],
  ["PM_DEFERRAL","延期与跳过","due"],["OIL","油品","lube"],["POINT","润滑五定","lube"],["RECORD","润滑记录","lube"],
] as const;
const visible=computed(()=>tabs.filter(v=>auth.can("pm:"+v[2]+":view")||v[0]==="DUE"&&auth.can("pm:lube:view")));
const states:Record<string,string>={
  PENDING:"待安排",PLANNED:"已排入",DONE:"已完成",CANCELLED:"已取消",READY:"待生成",OPEN:"待执行",REVIEW:"来源重合待核",
  BACKLOG:"停机待办",GENERATED:"已生成",DEFERRED:"已延期",SKIPPED:"已跳过",DRAFT:"草稿",PENDING_APPROVAL:"审批中",
  RELEASED:"已下达",CLOSED:"已关闭",SCHEDULED:"待生效",PUBLISHED:"已发布",ACTIVE:"生效",PAUSED:"暂停",REPLACED:"已覆盖",
  APPROVED:"已批准",APPLIED:"已应用",RETIRED:"已退役",REJECTED:"已驳回",SPLIT:"已分解",IN_PROGRESS:"执行中",
};
const labels:Record<string,string>={
  create:"新增",submit:"提交审批",generate:"生成工单",pause:"暂停",resume:"恢复",copy:"复制到子类",retire:"废止",announce:"发起宣贯",
  print:"导出 Word","apply-to-equipments":"应用到设备",cancel:"取消待办",defer:"申请延期",skip:"申请跳过",close:"关闭计划",
  demand:"汇总备件",item:"添加计划项",change:"申请变更",edit:"调整排期",
};
const root="/api/v1/pm/";
const kind=ref("");
const rows=ref<Row[]>([]);
const items=ref<Row[]>([]);
const warnings=ref<string[]>([]);
const actions=ref<string[]>([]);
const selected=ref<Row>();
const plan=ref<Row>();
const chosen=ref<string[]>([]);
const query=ref("");
const month=ref("");
const mode=ref("");
const notice=ref("");
const busy=ref(false);
const error=ref("");
const history=ref<M["PmHistory"][]>([]);
const reading=ref<M["Assignment"][]>([]);
const demand=ref<M["PmLine"][]>([]);
const filtered=computed(()=>rows.value.filter(v=>(!month.value||v.start?.startsWith(month.value))&&
  [v.title,v.equipment,v.unit,v.status,states[v.status??""],v.id].some(t=>t?.includes(query.value))));
const totals=computed(()=>{
  const map=new Map<string,{name:string;quantity:number;count:number;met:number}>();
  if(kind.value==="RECORD")for(const row of filtered.value){
    const use=row.detail as unknown as Use;
    const name=[row.start?.slice(0,7),row.unit,row.equipment,use.oil.grade,use.oil.unit].join(" · ");
    const key=name+use.oilId;
    const total=map.get(key)??{name,quantity:0,count:0,met:0};
    total.quantity+=Number(use.quantity);total.count++;if(use.onTime)total.met++;
    map.set(key,total);
  }
  return [...map.values()];
});
const emptyWork=():Work=>({title:"",level:"ITEM",hours:0,cost:0,permits:[],parts:[]});
const work=ref<Work>(emptyWork());
const steps=ref<M["PmStep"][]>([]);
const newStep=():M["PmStep"]=>({section:"检修内容",text:"",measured:false,acceptance:false});
const blank=()=>({equipment:"",classification:"",point:"",post:"",org:"",target:"",title:"",date:"",end:"",until:"",
  priority:"",reason:"",reasonCode:"",cycle:"",scope:"",type:"MONTHLY",mode:"FLOATING",statutory:false,interval:"",unit:"DAY",
  runtimeHours:"",firstHours:"",month:"",checkItem:"",severity:"ALARM",failureMode:"",executor:"",backlog:"",annual:"",dailyHours:"",
  grade:"",category:"",code:"",oilUnit:"",oil:"",checkpoint:"",change:"",refill:"",changeDays:"",refillDays:"",refillDate:"",changeDate:"",
  operation:"ADD",item:"",opId:crypto.randomUUID()});
const f=reactive(blank());
const explanations=ref<Record<string,string>>({});
const planMode=computed(()=>["change","edit","item"].includes(mode.value));
const formWork=computed(()=>planMode.value&&f.operation!=="CANCEL"||mode.value==="create"&&["PROC","STANDARD","BACKLOG"].includes(kind.value));
const title=computed(()=>tabs.find(v=>v[0]===kind.value)?.[1]);
const detail=computed(()=>selected.value?.detail as unknown as Record<string,unknown>|undefined);
function rearrange(n:number){
  const moved=steps.value.splice(n,1)[0];
  if(moved)steps.value.splice(n-1,0,moved);
}
const oils=ref<Row[]>([]);
const pool=ref<Row[]>([]);
const get=<T,>(url:string)=>rawRequest<T>(url,{method:"GET",cache:"no-store"});
const post=<T,>(url:string,body:unknown)=>rawRequest<T>(root+url,{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify(body)});
let epoch=0;
function reset(){
  rows.value=[];items.value=[];chosen.value=[];selected.value=undefined;plan.value=undefined;
  history.value=[];mode.value="";warnings.value=[];reading.value=[];demand.value=[];pool.value=[];oils.value=[];
  actions.value=[];query.value="";month.value="";error.value="";notice.value="";
  Object.assign(f,blank());work.value=emptyWork();steps.value=[];explanations.value={};
}
async function run(job:(valid:()=>boolean)=>Promise<void>,replace=false){
  if(busy.value&&!replace)return;
  const login=auth.user;
  const n=++epoch;
  const valid=()=>login===auth.user&&n===epoch;
  busy.value=true;error.value="";notice.value="";
  try{await job(valid);}catch(e){
    if(valid()){
      if(e instanceof ApiError&&(e.status===httpStatus.forbidden||e.status===httpStatus.notFound||e.status===httpStatus.unauthorized))reset();
      else if(e instanceof ApiError&&e.status===httpStatus.conflict){mode.value="";selected.value=undefined;plan.value=undefined;items.value=[];history.value=[];}
      error.value=errorMessage(e);
    }
  }
  finally{if(valid())busy.value=false;}
}
async function show(k:string,id:string,valid:()=>boolean){
  const fresh=await get<Row>(root+"register/"+k+"/"+id);
  const h=await get<M["PmHistory"][]>(root+"register/"+k+"/"+id+"/history");
  let head=k==="PLAN"?fresh:undefined;
  if(k==="ITEM")head=await get<Row>(root+"register/PLAN/"+fresh.parent);
  const list=head?await get<M["PmBoard"]>(root+"register/ITEM?parent="+head.id):undefined;
  const assignments=k==="PROC"&&(fresh.status==="PUBLISHED"||fresh.status==="RETIRED")?await get<M["Assignment"][]>("/api/v1/knowledge/my-reading"):[];
  if(!valid())return;
  mode.value="";demand.value=[];selected.value=fresh;history.value=h;plan.value=head;items.value=list?.rows??[];
  warnings.value=list?.warnings??[];reading.value=assignments.filter(a=>a.sourceId===fresh.id);
}
function open(row:Row){
  mode.value="";selected.value=undefined;history.value=[];demand.value=[];reading.value=[];
  void run(valid=>show(row.kind!,row.id!,valid));
}
async function load(k:string,valid:()=>boolean,id?:string){
  reset();kind.value=k;
  if(!k)return;
  const board=await get<M["PmBoard"]>(root+"register/"+k);
  if(!valid())return;
  rows.value=board.rows??[];actions.value=board.availableActions??[];
  if(id)await show(k,id,valid);
}
watch([()=>route.fullPath,()=>auth.user],()=>{
  const k=String(route.params.kind??route.query.tab??visible.value[0]?.[0]??"").toUpperCase();
  void run(valid=>load(k,valid,route.params.id?String(route.params.id):undefined),true);
},{immediate:true});
function fill(line:Item){
  Object.assign(f,{equipment:line.equipment,date:line.start,end:line.end,executor:line.executor,annual:line.annual??"",backlog:line.backlog??""});
  work.value=JSON.parse(JSON.stringify(line.work)) as Work;
}
function selectItem(){
  const item=items.value.find(v=>v.id===f.item);
  if(item)fill((item.detail as unknown as Line).item);
}
function takeBacklog(){
  const row=pool.value.find(v=>v.id===f.backlog);
  if(!row)return;
  f.equipment=row.equipment??"";
  work.value=JSON.parse(JSON.stringify((row.detail as unknown as M["PmBacklog"]).work)) as Work;
}
const demandInput=()=>kind.value==="BACKLOG"?{backlog:chosen.value}:{plan:plan.value?.id};
watch(chosen,()=>{demand.value=[];});
async function validateOffice(file:Blob){
  if((await file.slice(0,2).text())!=="PK")throw new Error("导出文件格式不符");
}
function start(action:string){
  void run(async valid=>{
    Object.assign(f,blank());work.value=emptyWork();steps.value=[newStep()];explanations.value={};
    if(action==="edit"&&selected.value)fill((selected.value.detail as unknown as Line).item);
    if(action==="create"&&kind.value==="POINT"){
      const data=await get<M["PmBoard"]>(root+"register/OIL");if(valid())oils.value=data.rows??[];
    }
    if(["item","change"].includes(action)&&auth.can("pm:backlog:view")){
      const data=await get<M["PmBoard"]>(root+"register/BACKLOG");if(valid())pool.value=(data.rows??[]).filter(v=>v.status==="PENDING");
    }
    if(action==="print")return downloadFile(root+"procedures/"+selected.value?.id+"/original.docx","检修规程.docx",{
      signal:new AbortController().signal,stillCurrent:valid,validate:validateOffice,
    });
    if(action==="demand"){
      const lines=await post<M["PmLine"][]>("demand",demandInput());
      if(valid()){demand.value=lines;notice.value="已按存货和单位汇总。未知库存保留待核。";}
      return;
    }
    if(valid()){mode.value=action;if(action==="create"){selected.value=undefined;plan.value=undefined;}}
  });
}
function excel(){
  void run(async valid=>{
    const file=await client.POST("/api/v1/pm/demand.xlsx",{body:demandInput(),parseAs:"blob"}).then(unwrap);
    await validateOffice(file);if(!valid())return;
    const link=document.createElement("a");link.href=URL.createObjectURL(file);link.download="检修备件需求.xlsx";link.click();URL.revokeObjectURL(link.href);
  });
}
const num=(v:string)=>v===""?undefined:Number(v);
async function saveItem(item:Item,valid:()=>boolean,id?:string){
  const head=plan.value;
  if(!head?.id)return;
  await post("plans/"+head.id+"/items?version="+head.version+(id?"&item="+id:""),item);
  if(valid())await load("PLAN",valid,head.id);
}
function move(row:Row,start:string,end:string){
  void run(valid=>saveItem({...((row.detail as unknown as Line).item),start,end},valid,row.id));
}
function save(){
  void run(async valid=>{
    const row=selected.value;
    const k=kind.value;
    let result:Row;
    if(mode.value==="create"){
      const options:Record<string,[string,unknown]>={
        PLAN:["plans",{type:f.type,title:f.title,start:f.date}],
        CAPACITY:["capacities",{executor:f.executor,dailyHours:num(f.dailyHours)}],
        PROC:["procedures",{classification:f.classification,work:work.value,steps:steps.value,effective:f.date,cycle:f.cycle,scope:f.scope}],
        STANDARD:["standards",{classification:f.classification,equipment:f.equipment||undefined,work:work.value,point:f.point,mode:f.mode,
          statutory:f.statutory,interval:num(f.interval),unit:f.interval?f.unit:undefined,month:num(f.month),firstDate:f.date||undefined,
          runtimeHours:num(f.runtimeHours),firstHours:num(f.firstHours),checkItem:f.checkItem||undefined,severity:f.checkItem?f.severity:undefined,
          post:f.post||undefined,failureMode:f.failureMode}],
        BACKLOG:["backlog?opId="+f.opId,{equipment:f.equipment,work:work.value,priority:f.priority}],
        OIL:["oil-products",{grade:f.grade,category:f.category,code:f.code,unit:f.oilUnit}],
        POINT:["lube-points",{equipment:f.equipment,point:f.point,checkpoint:f.checkpoint,oil:f.oil,org:f.org||undefined,post:f.post||undefined,
          change:num(f.change),refill:num(f.refill),changeDays:num(f.changeDays),refillDays:num(f.refillDays),changeDate:f.changeDate,refillDate:f.refillDate}],
      };
      const [path,input]=options[k]!;
      result=await post<Row>(path,input);
    }else if(planMode.value){
      const line:Item={equipment:f.equipment,executor:f.executor,start:f.date,end:f.end,backlog:f.backlog||undefined,annual:f.annual||undefined,work:work.value};
      if(mode.value!=="change")return saveItem(line,valid,mode.value==="edit"?row?.id:undefined);
      result=await post("plans/"+plan.value?.id+"/actions/change",{version:plan.value?.version,type:f.operation,item:f.operation==="ADD"?undefined:f.item,
        proposed:f.operation==="CANCEL"?undefined:line,reason:f.reason});
    }else if(mode.value==="defer"||mode.value==="skip"){
      result=await post("deferrals",{action:mode.value.toUpperCase(),ids:[...new Set([...chosen.value,row?.id])],reasonCode:f.reasonCode,
        reason:f.reason,until:f.until||undefined});
    }else result=await post("register/"+row?.kind+"/"+row?.id+"/actions/"+mode.value,{version:row?.version,reason:f.reason||undefined,
      target:f.target||undefined,date:f.date||undefined,explanations:explanations.value});
    if(!result.id||!result.kind)throw new Error("未收到对象编号");
    if(valid())await load(result.kind,valid,result.id);
    if(valid())notice.value="已保存，显示最新记录";
  });
}
function confirmRead(id:string){
  void run(async valid=>{
    await rawRequest("/api/v1/knowledge/read-campaigns/"+id+"/actions/confirm",{method:"POST"});
    if(valid())await show("PROC",selected.value!.id!,valid);
  });
}
</script>
<template>
  <main
    class="pm"
    :aria-busy="busy"
  >
    <h1>预防维护与检修</h1>
    <nav class="bar">
      <RouterLink
        v-if="auth.can('pm:forecast:view') && auth.can('inspection:record:view') && auth.can('asset:equipment:view')"
        to="/pm/forecasts"
      >
        状态预测
      </RouterLink><RouterLink
        v-for="t in visible"
        :key="t[0]"
        :to="{path:'/pm',query:{tab:t[0]}}"
        :aria-current="kind===t[0]?'page':undefined"
      >
        {{ t[1] }}
      </RouterLink>
    </nav>
    <p
      v-if="error"
      role="alert"
    >
      {{ error }}
    </p><p role="status">
      {{ busy?'处理中…':notice }}
    </p>
    <div class="bar">
      <h2>{{ title||'计划项' }}</h2>
      <label>查找 <input
        v-model.trim="query"
        type="search"
        placeholder="项目、状态、设备或单位编号"
      ></label>
      <label>日期 <input
        v-model="month"
        type="month"
      ></label>
      <button
        :disabled="busy"
        @click="run(valid=>load(kind,valid,selected?.id))"
      >
        刷新
      </button>
      <button
        v-for="k in actions"
        :key="k"
        :disabled="busy"
        @click="start(k)"
      >
        {{ labels[k] }}
      </button>
      <button
        v-if="kind==='BACKLOG'"
        :disabled="busy||!chosen.length"
        @click="start('demand')"
      >
        已选 {{ chosen.length }} 项备件
      </button>
    </div>
    <p v-if="chosen.length&&kind==='DUE'">
      勾选 {{ chosen.length }} 项。打开其中一项可申请整单延期或跳过，审批期间保留原期限。<button @click="chosen=[]">
        清空勾选
      </button>
    </p>
    <div class="scroll">
      <table>
        <thead>
          <tr>
            <th v-if="['BACKLOG','DUE'].includes(kind)">
              选择
            </th><th>项目</th><th>状态</th><th>原到期 / 小时</th><th>当前日期</th><th>设备</th><th>去向</th>
          </tr>
        </thead>
        <tbody>
          <tr
            v-for="r in filtered"
            :key="r.id"
            :class="{picked:r.id===selected?.id}"
          >
            <td v-if="['BACKLOG','DUE'].includes(kind)">
              <input
                v-model="chosen"
                type="checkbox"
                :value="r.id"
                :aria-label="r.title"
              >
            </td>
            <td>
              <button @click="open(r)">
                {{ r.title }}
              </button>
            </td><td>{{ states[r.status??'']??r.status }}</td>
            <td>{{ r.originalDate||'—' }} / {{ r.originalHours??'—' }}</td><td>{{ r.start||'—' }} {{ r.end?' 至 '+r.end:'' }}</td>
            <td>{{ r.equipment }}</td><td>
              <RouterLink
                v-if="r.order"
                :to="'/maint/work-orders/'+r.order"
              >
                查看工单
              </RouterLink>
              <span v-else>{{ r.destination||'—' }}</span>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
    <p v-if="!filtered.length&&!busy">
      当前条件下没有记录
    </p>
    <p
      v-for="t in totals"
      :key="t.name"
    >
      {{ t.name }} · 合计 {{ Number(t.quantity.toFixed(4)) }} · 按期 {{ t.met }} / {{ t.count }} 次
    </p>
    <section v-if="plan?.start&&plan.end">
      <h3>
        <button @click="open(plan)">
          {{ plan.title }}
        </button> · {{ items.length }} 项
      </h3>
      <p
        v-for="message in warnings"
        :key="message"
        role="alert"
      >
        {{ message }}
      </p>
      <PlanningChart
        :items="items"
        :start="plan.start"
        :end="plan.end"
        :editable="!!plan.availableActions?.includes('item')&&!busy"
        @move="move"
        @open="open"
      />
    </section>
    <section v-if="selected">
      <h3>{{ selected.title }} · {{ states[selected.status??'']??selected.status }}</h3>
      <p>编号 {{ selected.id }}　版本 {{ selected.version }}　所属单位 {{ selected.unit }}</p>
      <div class="bar">
        <button
          v-for="k in selected.availableActions?.filter(action => action !== 'to-project')"
          :key="k"
          :disabled="busy"
          @click="start(k)"
        >
          {{ labels[k]??k }}
        </button>
        <RouterLink
          v-if="selected.kind==='BACKLOG'&&selected.availableActions?.includes('to-project')&&auth.can('project:project:apply')"
          :to="{path:'/project/projects',query:{backlog:selected.id,rev:selected.version,equipment:selected.equipment}}"
        >
          从本待办立项
        </RouterLink>
        <RouterLink
          v-if="selected.kind==='BACKLOG'&&selected.parent&&detail?.sourceType==='WO'"
          :to="'/maint/work-orders/'+selected.parent"
        >
          来源工单
        </RouterLink>
        <RouterLink
          v-if="selected.kind==='BACKLOG'&&selected.parent&&detail?.sourceType==='PREDICTIVE'"
          :to="'/pm/forecasts/'+selected.parent"
        >
          来源预测预警
        </RouterLink>
        <RouterLink
          v-if="selected.kind==='BACKLOG'&&selected.parent&&detail?.sourceType==='DUE'"
          :to="'/pm/due/'+selected.parent"
        >
          来源到期项
        </RouterLink>
        <RouterLink
          v-if="selected.kind==='DUE'&&detail?.backlog"
          :to="'/pm/backlog/'+detail.backlog"
        >
          停机待办
        </RouterLink>
        <RouterLink
          v-if="selected.kind==='ITEM'&&detail?.procedure"
          :to="'/pm/proc/'+detail.procedure"
        >
          所用规程
        </RouterLink>
      </div>
      <p v-if="selected.status==='REVIEW'">
        该异常已有报修来源，保留本次到期，等待业务确认后处理。
      </p>
      <p v-if="selected.kind==='DUE'&&detail?.statutory">
        法定日期按原计划保留。
      </p>
      <p v-if="selected.kind==='DUE'&&detail?.request">
        申请审批中，当前到期项保留。
      </p>
      <details :open="selected.kind==='PROC'">
        <summary>内容与依据</summary><DetailFields :value="detail" />
      </details>
      <template
        v-for="task in reading"
        :key="task.id"
      >
        <button
          v-if="task.id&&task.availableActions?.includes('confirm')"
          :disabled="busy"
          @click="confirmRead(task.id)"
        >
          确认已阅读并理解本版规程
        </button>
        <span v-if="task.confirmedAt">已确认 {{ task.confirmedAt }}</span>
      </template>
      <details>
        <summary>历史版本（{{ history.length }}）</summary>
        <details
          v-for="h in history"
          :key="h.version"
        >
          <summary>版本 {{ h.version }} · {{ h.at }} · {{ states[h.status??'']??h.status }}</summary>
          <DetailFields :value="h.detail" />
        </details>
      </details>
    </section>
    <section v-if="demand.length">
      <div class="bar">
        <h3>备件需求</h3><button @click="excel">
          导出 Excel
        </button>
      </div>
      <table>
        <thead><tr><th>编码</th><th>名称</th><th>用量</th><th>仓库</th><th>机旁</th><th>缺口</th></tr></thead>
        <tbody>
          <tr
            v-for="v in demand"
            :key="String(v.code)+v.unit"
          >
            <td>{{ v.code }}</td><td>{{ v.name }}</td><td>{{ v.quantity }} {{ v.unit }}</td>
            <td>{{ v.warehouse }}</td><td><DetailFields :value="v.side" /></td><td>{{ v.shortage }}</td>
          </tr>
        </tbody>
      </table>
    </section>
    <form
      v-if="mode"
      @submit.prevent="save"
    >
      <h3>{{ labels[mode] }} · {{ selected?.title||title }}</h3>
      <fieldset
        v-if="mode==='change'"
        class="bar"
      >
        <legend>变更申请</legend>
        <label>操作<select v-model="f.operation"><option value="ADD">增项</option><option value="EDIT">调整</option>
          <option value="DEFER">延期</option><option value="CANCEL">取消</option></select></label>
        <label v-if="f.operation!=='ADD'">原计划项<select
          v-model="f.item"
          required
          @change="selectItem"
        >
          <option
            v-for="r in items"
            :key="r.id"
            :value="r.id"
          >{{ r.title }} · {{ r.start }}</option></select></label>
      </fieldset>
      <div
        v-if="planMode&&f.operation!=='CANCEL'"
        class="bar"
      >
        <label v-if="pool.length">停机待办<select
          v-model="f.backlog"
          @change="takeBacklog"
        ><option value="">不引用</option>
          <option
            v-for="r in pool"
            :key="r.id"
            :value="r.id"
          >{{ r.title }}</option></select></label>
        <label>年计划项编号<input
          v-model.trim="f.annual"
          placeholder="分解时沿用年度关联待办"
        ></label>
        <label>结束<input
          v-model="f.end"
          type="date"
          required
        ></label>
      </div>
      <div
        v-if="formWork||mode==='create'"
        class="bar"
      >
        <label v-if="planMode||['BACKLOG','STANDARD','POINT'].includes(kind)">设备编号<input
          v-model.trim="f.equipment"
          :required="kind!=='STANDARD'"
          :placeholder="kind==='STANDARD'?'留空按设备类维护':''"
        ></label>
        <label v-if="['STANDARD','PROC'].includes(kind)">设备类编号<input
          v-model.trim="f.classification"
          required
        ></label>
        <label v-if="kind==='BACKLOG'">优先级编码<input
          v-model.trim="f.priority"
          required
        ></label>
        <label v-if="planMode||kind==='CAPACITY'">执行单位编号<input
          v-model.trim="f.executor"
          required
        ></label>
        <label v-if="kind==='CAPACITY'">日工时<input
          v-model="f.dailyHours"
          type="number"
          step="any"
          min="0"
          required
        ></label>
        <template v-if="kind==='PLAN'&&!planMode">
          <label>计划名称<input
            v-model.trim="f.title"
            required
          ></label><label>周期<select v-model="f.type">
            <option value="ANNUAL">年计划</option><option value="MONTHLY">月计划</option></select></label>
        </template>
        <label v-if="planMode||['STANDARD','PROC','PLAN'].includes(kind)">{{ kind==='PROC'?'生效日期':kind==='STANDARD'?'首次到期':planMode?'开始日期':'周期首日' }}
          <input
            v-model="f.date"
            type="date"
            :required="kind!=='STANDARD'"
          ></label>
        <label v-if="['STANDARD','POINT'].includes(kind)">部位<input
          v-model.trim="f.point"
          required
        ></label>
        <label v-if="['STANDARD','POINT'].includes(kind)">执行岗位编号<input v-model.trim="f.post"></label>
      </div>
      <WorkFields
        v-if="formWork"
        v-model="work"
      />
      <template v-if="mode==='create'&&kind==='PROC'">
        <div class="bar">
          <label>检修周期<input
            v-model.trim="f.cycle"
            required
          ></label><label>适用范围<input v-model.trim="f.scope"></label>
        </div>
        <fieldset
          v-for="(v,n) in steps"
          :key="n"
          class="bar"
        >
          <legend>步骤 {{ n+1 }}</legend>
          <label>章节<input
            v-model.trim="v.section"
            required
          ></label>
          <label>操作<textarea
            v-model.trim="v.text"
            required
          /></label><label>标准<textarea v-model.trim="v.standard" /></label>
          <label>质控点<select v-model="v.control"><option :value="undefined">无</option><option>H</option><option>W</option><option>R</option></select></label>
          <label><input
            v-model="v.acceptance"
            type="checkbox"
          >验收项</label><label><input
            v-model="v.measured"
            type="checkbox"
          >实测</label>
          <template v-if="v.measured">
            <label>下限<input
              v-model.number="v.lower"
              type="number"
              step="any"
            ></label>
            <label>上限<input
              v-model.number="v.upper"
              type="number"
              step="any"
            ></label>
          </template>
          <button
            type="button"
            :disabled="n===0"
            @click="rearrange(n)"
          >
            上移
          </button>
          <button
            type="button"
            :disabled="steps.length===1"
            @click="steps.splice(n,1)"
          >
            移除
          </button>
        </fieldset>
        <button
          type="button"
          @click="steps.push(newStep())"
        >
          增加步骤
        </button>
      </template>
      <fieldset
        v-if="mode==='create'&&kind==='STANDARD'"
        class="bar"
      >
        <legend>触发条件（日期与运行小时取先到）</legend>
        <label>周期方式<select v-model="f.mode"><option value="FLOATING">浮动</option><option value="FIXED">固定</option></select></label>
        <label><input
          v-model="f.statutory"
          type="checkbox"
        >法定日期</label>
        <label>间隔<input
          v-model="f.interval"
          type="number"
          min="1"
        ></label>
        <label>单位<select v-model="f.unit"><option value="DAY">日</option><option value="WEEK">周</option><option value="MONTH">月</option><option value="YEAR">年</option></select></label>
        <label>固定月份<input
          v-model="f.month"
          type="number"
          min="1"
          max="12"
        ></label>
        <label>首次小时<input
          v-model="f.firstHours"
          type="number"
          step="any"
          min="0"
        ></label>
        <label>小时间隔<input
          v-model="f.runtimeHours"
          type="number"
          step="any"
          min="0"
        ></label>
        <label>监测项目编号<input v-model.trim="f.checkItem"></label><label>触发级别<select v-model="f.severity">
          <option value="WARN">预警</option><option value="ALARM">报警</option><option value="URGENT">紧急</option></select></label>
        <label>失效模式<input v-model.trim="f.failureMode"></label>
      </fieldset>
      <div
        v-if="mode==='create'&&kind==='OIL'"
        class="bar"
      >
        <label>油品牌号<input
          v-model.trim="f.grade"
          required
        ></label>
        <label>类别<select
          v-model="f.category"
          required
        ><option value="LUBE_OIL">润滑油</option><option value="GREASE">润滑脂</option>
          <option value="HYDRAULIC">液压油</option><option value="TURBINE">透平油</option><option value="GEAR">齿轮油</option>
          <option value="COMPRESSOR">压缩机油</option><option value="TRANSFORMER">变压器油</option></select></label>
        <label>存货编码<input
          v-model.trim="f.code"
          required
        ></label><label>单位<input
          v-model.trim="f.oilUnit"
          required
        ></label>
      </div>
      <fieldset
        v-if="mode==='create'&&kind==='POINT'"
        class="bar"
      >
        <legend>定点、定质、定人、定量、定期</legend>
        <label>检查点编号<input
          v-model.trim="f.checkpoint"
          required
        ></label>
        <label>油品<select
          v-model="f.oil"
          required
        ><option
          v-for="v in oils"
          :key="v.id"
          :value="v.id"
        >{{ v.title }}</option></select></label>
        <label>责任组织编号（与岗位二选一）<input v-model.trim="f.org"></label>
        <label>换油量<input
          v-model="f.change"
          type="number"
          step="any"
          min="0"
          required
        ></label>
        <label>换油周期（天）<input
          v-model="f.changeDays"
          type="number"
          min="1"
          required
        ></label>
        <label>首次换油<input
          v-model="f.changeDate"
          type="date"
          required
        ></label>
        <label>补油量<input
          v-model="f.refill"
          type="number"
          step="any"
          min="0"
          required
        ></label>
        <label>补油周期（天）<input
          v-model="f.refillDays"
          type="number"
          min="1"
          required
        ></label>
        <label>首次补油<input
          v-model="f.refillDate"
          type="date"
          required
        ></label>
      </fieldset>
      <div class="bar">
        <label v-if="['copy','apply-to-equipments','announce'].includes(mode)">
          {{ mode==='copy'?'子类编号':mode==='announce'?'宣贯岗位编号（留空按专业）':'应用设备编号' }}
          <input
            v-model.trim="f.target"
            :required="mode!=='announce'"
          ></label>
        <label v-if="mode==='copy'||mode==='announce'">{{ mode==='copy'?'生效日期':'阅读期限' }}<input
          v-model="f.date"
          type="date"
          required
        ></label>
        <template v-if="mode==='defer'||mode==='skip'">
          <span>当前到期项及勾选项共 {{ new Set([...chosen,selected?.id]).size }} 项</span>
          <label>原因分类<select
            v-model="f.reasonCode"
            required
          ><option value="PRODUCTION">生产不允许停机</option><option value="SPARE">备件未到</option>
            <option value="RESOURCE">人力不足</option><option value="CONDITION_OK">状态监测良好</option><option value="OTHER">其他</option></select></label>
          <label v-if="mode==='defer'">延期至<input
            v-model="f.until"
            type="date"
            required
          ></label>
        </template>
        <label v-if="['defer','skip','cancel','retire','change'].includes(mode)">原因<textarea
          v-model.trim="f.reason"
          required
          maxlength="230"
        /></label>
        <template v-if="mode==='close'">
          <label
            v-for="row in items.filter(v=>v.status!=='DONE')"
            :key="row.id"
          >
            {{ row.title }}未完成说明<textarea
              v-model.trim="explanations[row.id!]"
              required
            /></label>
        </template>
      </div>
      <div class="bar">
        <button
          type="submit"
          :disabled="busy"
        >
          确认{{ labels[mode] }}
        </button><button
          type="button"
          @click="mode=''"
        >
          返回
        </button>
      </div>
    </form>
  </main>
</template>
<style scoped>
.pm {padding:18px; max-width:100%; color:#24384b; font-size:14px}
h1 {font-size:21px} h2,h3 {font-size:16px}
nav,section,form {border-block-start:1px solid #c9d4dd; padding-block:12px}
nav a {padding:6px; color:inherit; text-decoration:none}
a[aria-current] {border-bottom:3px solid currentColor; font-weight:bold}
:deep(.bar) {display:flex; align-items:center; flex-wrap:wrap; gap:10px 15px; margin-block:10px}
:deep(fieldset) {border:1px solid #c9d4dd; margin-block:10px; min-width:0}
:deep(label) {display:grid; gap:4px; grid-auto-flow:column; align-items:center}
:deep(input),:deep(select),:deep(button),:deep(textarea) {border:1px solid #9aabba; padding:6px; background:white; color:inherit; max-width:100%}
:deep(button),summary {cursor:pointer} :deep(button:disabled) {opacity:.55}
:deep(button:hover),.picked,:deep([aria-pressed=true]) {background:#e3eef7}
[role=alert] {color:#a12d20}
.scroll {overflow:auto; max-height:40vh}
table {width:100%; border-collapse:collapse; font-variant-numeric:tabular-nums}
th,td {padding:8px; text-align:left; border-block-end:1px solid #d7e0e8; overflow-wrap:anywhere}
th {background:#eff3f6; position:sticky; top:0; white-space:nowrap}
details {margin:8px 0; padding:5px}
summary {font-weight:600; margin-bottom:6px}
</style>
