<script setup lang="ts">
import { computed, reactive, ref, watch, nextTick } from "vue";
import { useRoute } from "vue-router";
import type { components } from "@/api/generated/schema";
import { rawRequest } from "@/api/client";
import { ApiError, errorMessage, httpStatus } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";

type M = components["schemas"];
type Row = M["ComplianceTask"];
type History = M["TaskHistory"];
const auth=useAuthStore(), route=useRoute();
const kinds: Record<string,string> = {SE_INSPECTION:"特种检验", SE_SELF_CHECK:"年度自检", SV_CALIBRATION:"安全阀",
  RD_REPLACE:"爆破片", METER_VERIFY:"计量器具", INST_CALIBRATION:"在线仪表"};
const states: Record<string,string> = {PLANNED:"待执行", IN_PROGRESS:"执行中", RECTIFY:"待整改", DONE:"已完成",
  CANCELLED:"已撤回", DRAFT:"待送检", SENT:"送检中", RETURNED:"已返回", CLOSED:"已关闭"};
const actions: Record<string,string> = {start:"开始或委托","pre-use":"使用前检查",issue:"下发自检",send:"送出",return:"返回登记",complete:"录入报告",
  recheck:"整改后复查",order:"转维修单",close:"关闭送检单",reading:"现场采集"};
const labels: Record<string,string> = {QUALIFIED:"合格", PERMITTED:"准用", RESTRICTED:"限用", PROHIBITED:"禁用"};
const root="/api/v1/specialty/";
const today=new Intl.DateTimeFormat("sv-SE",{timeZone:"Asia/Shanghai"}).format(new Date());
const year=ref("");
const rows=ref<Row[]>([]), history=ref<History>(), validity=ref<M["MeterValidity"]>();
const selected=computed(()=>history.value?.task);
const kind=computed(()=>selected.value?.definition?.kind);
const action=ref(""), filter=ref(""), status=ref(""), search=ref(""), date=ref(today);
const message=ref(""), busy=ref(false), receipt=ref("");
const template=ref(""), deadline=ref(""), checked=ref<string[]>([]);
const group=ref(""), showNew=ref(false), showSource=ref(false);
const source=reactive({equipment:"",sourceNo:"",description:"",location:""});
const sources=ref<M["RadSourceRef"][]>([]);
const form=reactive({equipment:"",kind:"",subType:"",responsible:"",basis:"",months:"",days:"",firstDue:"",
  outsourced:false,forClass:false,banApplicable:false,stop:"",hours:"",cost:"",priority:"",
  number:"",model:"",range:"",accuracy:"",serial:"",grade:"",method:""});
const blank=()=>({agency:"",date:"",conclusion:"",reportNo:"",fileId:"",nextDue:"",grade:"",findings:"",label:"",
  orderType:"",foundAt:"",template:"",setPressure:"",openingPressure:"",reseatPressure:"",sealTest:"",sealNo:""});
const edit=reactive(blank());
const points=ref([{standard:"",before:"",after:"",tolerance:""}]);
const isResult=computed(()=>["return","complete"].includes(action.value));
const view=computed(()=>rows.value.filter(r=>(!filter.value||r.definition?.kind===filter.value)
  &&(!status.value||(status.value==="overdue"?r.overdue:status.value===r.sendStatus||status.value===r.status))
  &&(!group.value||r.classification===group.value)
  &&[r.code,r.name,r.registerCode,r.definition?.subType,r.definition?.meter?.number].join(" ").toLowerCase().includes(search.value.trim().toLowerCase())));
const selectedRows=computed(()=>view.value.filter(r=>checked.value.includes(r.id??"")&&r.availableActions?.includes("issue")));
const counts=computed(()=>{
  const active=view.value.filter(v=>v.status!=="CANCELLED");
  const done=active.filter(r=>r.status==="DONE").length;
  return { total:active.length,done,rate:active.length?(100*done/active.length).toFixed(1)+"%":"—",late:active.filter(r=>r.overdue).length };
});
let epoch=0, last="", key="", upload: File|undefined;
function op(data:unknown) {
  const current=JSON.stringify(data);
  if(current!==last){last=current;key=crypto.randomUUID();}
  return key;
}
function clear() {
  history.value=undefined;validity.value=undefined;action.value="";upload=undefined;
  Object.assign(edit,blank());points.value=[{standard:"",before:"",after:"",tolerance:""}];
}
async function run(fn:(current:()=>boolean)=>Promise<void>){
  if(busy.value)return;
  const local=epoch;
  const current=()=>local===epoch;
  busy.value=true;message.value="";receipt.value="";
  try{await fn(current);}catch(e){
    if(current()){
      message.value=errorMessage(e);
      if(e instanceof ApiError && (e.status===httpStatus.forbidden||e.status===httpStatus.notFound||e.status===httpStatus.unauthorized)){clear();rows.value=[];sources.value=[];}
    }
  }finally{if(current())busy.value=false;}
}
function get<T>(url:string){return rawRequest<T>(root+url,{method:"GET",cache:"no-store"});}
function post<T>(url:string,input:object){
  return rawRequest<T>(root+url,{method:"POST",headers:{"Content-Type":"application/json"},
    body:JSON.stringify({...input,operation:op([url,input])})});
}
async function load(current:()=>boolean,id?:string){
  const list=await get<Row[]>("compliance-tasks"+(year.value?"?year="+encodeURIComponent(year.value):""));
  const detail=id?await get<History>("compliance-tasks/"+encodeURIComponent(id)):undefined;
  if(!current())return;
  rows.value=list;checked.value=[];clear();history.value=detail;
}
function reload(){return run(c=>load(c));}
function open(id?:string){return run(async current=>{
  const detail=await get<History>("compliance-tasks/"+encodeURIComponent(id??""));
  if(current()){clear();history.value=detail;}
});}
watch([()=>auth.user,()=>route.params.id],()=>{
  epoch++;busy.value=false;rows.value=[];sources.value=[];clear();last="";
  void run(current=>load(current,typeof route.params.id==="string"?route.params.id:undefined));
},{immediate:true});
async function enroll(){
  await run(async current=>{
    const meter=form.kind==="METER_VERIFY";
    const se=form.kind.startsWith("SE_");
    const days=form.days.split(/[,，、 ]+/).filter(Boolean).map(Number);
    if(!days.length||days.some(n=>!Number.isInteger(n)||n<0)){message.value="请填写核定的提前提醒天数";return;}
    const body={equipment:form.equipment,firstDue:form.firstDue||undefined,forClass:se&&form.forClass,
      definition:{kind:form.kind,subType:form.subType,basis:form.basis,responsible:form.responsible,
        months:form.months?Number(form.months):undefined,remindDays:days,outsourced:form.outsourced,
        banApplicable:form.kind==="SE_INSPECTION"&&form.subType==="PERIODIC"&&form.banApplicable,
        shutdown:form.stop?{stop:form.stop,hours:Number(form.hours),cost:Number(form.cost),priority:form.priority}:undefined,
        meter:meter?{number:form.number,model:form.model,range:form.range,accuracy:form.accuracy,
          serial:form.serial,grade:form.grade,method:form.method}:undefined}};
    const result=await post<Row>("compliance-items",body);
    if(current()){await load(current,result.id);if(current()){showNew.value=false;receipt.value="已建立任务 "+result.code;}}
  });
}
function choose(name:string){
  Object.assign(edit,blank());points.value=[{standard:"",before:"",after:"",tolerance:""}];
  action.value=name;upload=undefined;
}
function file(event:Event){upload=(event.target as HTMLInputElement).files?.[0];edit.fileId="";}
function submit(){return run(async current=>{
  const t=selected.value;
  if(!t?.id)return;
  const name=action.value;
  if(upload&&!edit.fileId){
    const data=new FormData();data.set("file",upload);data.set("category","COMPLIANCE_REPORT");
    const proof=await rawRequest<{id:string}>("/api/v1/file/files",{method:"POST",body:data});
    if(!current())return;
    edit.fileId=proof.id;
  }
  const values=kind.value==="SV_CALIBRATION"?{setPressure:Number(edit.setPressure),openingPressure:Number(edit.openingPressure),
    reseatPressure:Number(edit.reseatPressure),sealTest:edit.sealTest,sealNo:edit.sealNo}:
    kind.value==="INST_CALIBRATION"?{points:points.value.map(p=>({standard:Number(p.standard),before:Number(p.before),
      after:Number(p.after),tolerance:Number(p.tolerance)}))}:undefined;
  const input={version:t.version,agency:edit.agency||undefined,template:edit.template||undefined,date:edit.date||undefined,
    conclusion:edit.conclusion||undefined,reportNo:edit.reportNo||undefined,fileId:edit.fileId||undefined,
    nextDue:edit.nextDue||undefined,grade:edit.grade||undefined,findings:edit.findings||undefined,label:edit.label||undefined,
    measurements:isResult.value?values:undefined,orderType:edit.orderType||undefined,foundAt:edit.foundAt?edit.foundAt+":00+08:00":undefined};
  await post<History>("compliance-tasks/"+t.id+"/actions/"+name,input);
  if(current()){await load(current,t.id);if(current())receipt.value=actions[name]+"已回读";}
});}
function issue(){return run(async current=>{
  const tasks=Object.fromEntries(selectedRows.value.map(r=>[r.id!,r.version]));
  await post("se/self-checks",{template:template.value,due:deadline.value,tasks});
  if(current())await load(current);
});}
function queryMeter(){return run(async current=>{
  const data=await get<M["MeterValidity"]>("meters/"+selected.value?.item+"/validity?day="+date.value);
  if(current())validity.value=data;
});}
function position(write:boolean){return run(async current=>{
  const items=write?[await post<M["RadSourceRef"]>("rad-sources",{equipment:source.equipment,sourceNo:source.sourceNo,description:source.description})]:
    await get<M["RadSourceRef"][]>("rad-sources?location="+encodeURIComponent(source.location));
  if(current())sources.value=items;
});}
function ledger(){return run(async current=>{
  const models=await get<M["PrintModelView"][]>("se/ledger/export");
  if(!current())return;
  if(!models.length||models.some(m=>!m.html)){message.value="没有可用的已核定台账";return;}
  const link=document.createElement("a");
  const url=URL.createObjectURL(new Blob(["<meta charset=utf-8><meta http-equiv=Content-Security-Policy content=\"default-src 'none';style-src 'unsafe-inline'\">",
    ...models.map(m=>m.html??"")],{type:"text/html;charset=utf-8"}));
  link.href=url;link.download="特种设备台账.html";link.click();URL.revokeObjectURL(url);
});}
const labelOnly=ref(false);
function printSheet(){labelOnly.value=false;window.print();}
async function printLabel(){
  await queryMeter();
  if(!validity.value||message.value)return;
  labelOnly.value=true;
  await nextTick();
  try {window.print();} finally {labelOnly.value=false;}
}
</script>
<template>
  <main :class="{labelOnly}">
    <header>
      <h1>检验与计量</h1><RouterLink to="/specialty/records">
        电气、仪表与专业检测
      </RouterLink>
      <button
        v-if="auth.can('specialty:compliance:edit')"
        @click="showNew=!showNew"
      >
        登记合规项目
      </button>
      <button @click="showSource=!showSource">
        放射源位置
      </button>
      <button
        v-if="auth.can('specialty:se:view')"
        :disabled="busy"
        @click="ledger"
      >
        按监管模板导出
      </button>
      <button @click="printSheet">
        打印当前清单与历史
      </button>
    </header>
    <p
      v-if="message"
      role="alert"
    >
      {{ message }}
    </p><p role="status">
      {{ busy?"正在办理…":receipt }}
    </p>
    <fieldset
      v-if="showNew"
      :disabled="busy"
    >
      <legend>依据已核定资料建项</legend>
      <form @submit.prevent="enroll">
        <label>实物 ID<input
          v-model.trim="form.equipment"
          required
        ></label>
        <label>项目<select
          v-model="form.kind"
          required
        ><option value="">请选择</option>
          <option
            v-for="(v,k) in kinds"
            :key="k"
            :value="k"
          >{{ v }}</option></select></label>
        <label>子类编码<input
          v-model.trim="form.subType"
          required
          placeholder="定检填 PERIODIC"
        ></label>
        <label>责任单位 ID<input
          v-model.trim="form.responsible"
          required
        ></label>
        <label>核定文件与版本<input
          v-model.trim="form.basis"
          required
        ></label>
        <label>首次应检日<input
          v-model="form.firstDue"
          type="date"
        ></label>
        <label>周期（月）<input
          v-model="form.months"
          type="number"
          min="1"
        ></label>
        <label>提前提醒天数<input
          v-model="form.days"
          required
          placeholder="多次提醒用逗号分隔"
        ></label>
        <label><input
          v-model="form.outsourced"
          type="checkbox"
        >外委</label>
        <label v-if="form.kind.startsWith('SE_')"><input
          v-model="form.forClass"
          type="checkbox"
        >同属地、专业与域的同分类后续登记沿用</label>
        <label v-if="form.kind==='SE_INSPECTION'&&form.subType==='PERIODIC'"><input
          v-model="form.banApplicable"
          type="checkbox"
        >已核准适用逾期禁用</label>
        <label>停机方式<select v-model="form.stop"><option value="">无需停机</option><option value="UNIT">装置停机</option><option value="SWITCH">切换</option></select></label>
        <template v-if="form.stop">
          <label>预计工时<input
            v-model="form.hours"
            required
            type="number"
            step="any"
            min="0"
          ></label>
          <label>预计费用<input
            v-model="form.cost"
            required
            type="number"
            step="any"
            min="0"
          ></label>
          <label>优先级编码<input
            v-model.trim="form.priority"
            required
          ></label>
        </template>
        <template v-if="form.kind==='METER_VERIFY'">
          <label>器具编号<input
            v-model.trim="form.number"
            required
          ></label><label>规格型号<input
            v-model.trim="form.model"
            required
          ></label>
          <label>量程<input
            v-model.trim="form.range"
            required
          ></label><label>准确度<input
            v-model.trim="form.accuracy"
            required
          ></label>
          <label>出厂号<input
            v-model.trim="form.serial"
            required
          ></label>
          <label>管理类别<select
            v-model="form.grade"
            required
          ><option>A</option><option>B</option><option>C</option></select></label>
          <label>方式<select
            v-model="form.method"
            required
          ><option value="VERIFICATION">检定</option><option value="CALIBRATION">校准</option>
            <option value="ONCE">一次性检定</option><option value="PRE_USE">使用前检查</option></select></label>
        </template>
        <button>保存并回读</button>
      </form>
    </fieldset>
    <section v-if="showSource&&!labelOnly">
      <h2>放射源 · 同位置资料</h2>
      <form
        v-if="auth.can('specialty:rad:edit')"
        @submit.prevent="position(true)"
      >
        <label>实物 ID<input
          v-model.trim="source.equipment"
          required
        ></label><label>源编号<input
          v-model.trim="source.sourceNo"
          required
        ></label>
        <label>位置说明与依据<input
          v-model.trim="source.description"
          required
        ></label><button>按当前安装登记</button>
      </form>
      <form @submit.prevent="position(false)">
        <label>位置 ID<input
          v-model.trim="source.location"
          required
        ></label><button>查询登记</button>
      </form>
      <p
        v-for="r in sources"
        :key="r.id"
      >
        {{ r.sourceNo }} · {{ r.description }} · {{ r.location }}
      </p>
      <p>只列有权查看的同位置登记，不能据此判断安全距离。</p>
    </section>
    <form @submit.prevent="reload">
      <label>应检年度<input
        v-model="year"
        type="text"
        inputmode="numeric"
        pattern="[0-9]{4}"
        placeholder="全部"
      ></label><button :disabled="busy">
        读取计划
      </button>
      <select
        v-model="filter"
        aria-label="专业项目"
      >
        <option value="">
          全部项目
        </option><option
          v-for="(v,k) in kinds"
          :key="k"
          :value="k"
        >
          {{ v }}
        </option>
      </select>
      <select
        v-model="status"
        aria-label="任务状态"
      >
        <option value="">
          全部状态
        </option><option value="overdue">
          已逾期
        </option>
        <option
          v-for="(v,k) in states"
          :key="k"
          :value="k"
        >
          {{ v }}
        </option>
      </select>
      <input
        v-model.trim="search"
        placeholder="实物、登记号、器具编号"
        aria-label="搜索"
      >
      <button
        type="button"
        @click="filter='METER_VERIFY';status='DRAFT'"
      >
        待送检
      </button>
      <button
        v-if="group"
        type="button"
        @click="group=''"
      >
        取消同类筛选
      </button>
    </form>
    <p>应检 {{ counts.total }} 项　已完成 {{ counts.done }} 项　完成率 {{ counts.rate }}　逾期 {{ counts.late }} 项</p>
    <form
      v-if="selectedRows.length"
      @submit.prevent="issue"
    >
      <label>自检模板 ID<input
        v-model.trim="template"
        required
      ></label><label>检查截止日<input
        v-model="deadline"
        required
        type="date"
      ></label>
      <button :disabled="busy">
        批量下发 {{ selectedRows.length }} 项
      </button>
    </form>
    <div class="scroll">
      <table>
        <thead><tr><th>实物 / 登记号</th><th>项目</th><th>到期日</th><th>送检与办理</th><th>完成日</th><th>该项限制</th></tr></thead>
        <tbody>
          <tr
            v-for="r in view"
            :key="r.id"
            :class="{chosen:r.id===selected?.id}"
          >
            <td>
              <input
                v-if="r.availableActions?.includes('issue')"
                v-model="checked"
                type="checkbox"
                :value="r.id"
                aria-label="选入自检"
              >
              <button @click="open(r.id)">
                {{ r.code }} · {{ r.name }}
              </button><br>{{ r.registerCode??r.definition?.meter?.number }}
            </td>
            <td>{{ kinds[r.definition?.kind??''] }} · {{ r.definition?.subType }}</td><td :class="{late:r.overdue}">
              {{ r.due }} {{ r.overdue?"逾期":"" }}
            </td>
            <td>{{ states[r.status??''] }} {{ states[r.sendStatus??''] }}</td><td>{{ r.completed??"—" }} {{ r.onTime==null?"":r.onTime?"按期":"超期" }}</td>
            <td>{{ r.blocked?"禁用":"—" }}</td>
          </tr>
        </tbody>
      </table>
      <p v-if="!view.length&&!busy">
        无可见记录
      </p>
    </div>
    <section v-if="selected">
      <header>
        <h2>{{ selected.code }}　{{ selected.name }} · 第 {{ selected.version }} 版</h2>
        <button @click="group=selected.classification??''">
          仅看同类
        </button><button @click="open(selected.id)">
          回读原件
        </button>
      </header>
      <p>依据 {{ selected.definition?.basis }}　责任单位 {{ selected.definition?.responsible }}　机构 {{ selected.agency??"—" }}</p>
      <p v-if="selected.definition?.meter">
        {{ selected.definition.meter.number }} · {{ selected.definition.meter.model }} · {{ selected.definition.meter.grade }} 类 · {{ selected.definition.meter.range }} · {{ selected.definition.meter.accuracy }}
      </p>
      <p v-if="selected.annual">
        专项检查 {{ selected.annual }}
      </p>
      <RouterLink
        v-if="selected.backlog"
        :to="'/pm/backlog/'+selected.backlog"
      >
        停机待办
      </RouterLink>
      <RouterLink
        v-if="selected.order"
        :to="'/maint/work-orders/'+selected.order"
      >
        整改工单
      </RouterLink>
      <form
        v-if="kind==='METER_VERIFY'"
        @submit.prevent="queryMeter"
      >
        <label>检定核对日<input
          v-model="date"
          type="date"
          required
          @input="validity=undefined"
        ></label><button>核对检定</button>
        <strong v-if="validity">{{ validity.reason }} · {{ validity.certificateNo }}　{{ validity.validFrom }} 至 {{ validity.validUntil }}</strong>
      </form>
      <nav>
        <button
          v-for="k in selected.availableActions"
          :key="k"
          :disabled="busy"
          @click="choose(k)"
        >
          {{ actions[k] }}
        </button>
      </nav>
      <fieldset
        v-if="action"
        :disabled="busy"
      >
        <legend>{{ actions[action] }}</legend>
        <form @submit.prevent="submit">
          <label v-if="['send','start','recheck'].includes(action)">执行单位或机构<input
            v-model.trim="edit.agency"
            maxlength="200"
            :required="action==='send'||selected.definition?.outsourced||kind==='SE_INSPECTION'"
          ></label>
          <template v-if="action==='issue'">
            <label>专项模板 ID<input
              v-model.trim="edit.template"
              required
            ></label><label>截止日期<input
              v-model="edit.date"
              type="date"
              required
            ></label>
          </template>
          <label v-if="action==='recheck'&&!selected.order">整改完成时间（厂区）<input
            v-model="edit.foundAt"
            type="datetime-local"
            required
          ></label>
          <template v-if="action==='order'">
            <label>发现时间（厂区）<input
              v-model="edit.foundAt"
              type="datetime-local"
              required
            ></label>
            <select
              v-model="edit.orderType"
              required
              aria-label="维修类型"
            >
              <option value="FAULT">
                故障维修
              </option><option value="SMALL_WORKS">
                零星工程
              </option>
            </select>
          </template>
          <template v-if="action==='pre-use'">
            <label>检查日期<input
              v-model="edit.date"
              type="date"
              :max="today"
              required
            ></label>
            <label>结果<select
              v-model="edit.conclusion"
              required
            ><option value="PASS">符合</option><option value="FAIL">发现问题</option></select></label>
          </template>
          <template v-if="isResult">
            <label>实际日期<input
              v-model="edit.date"
              type="date"
              :max="today"
              required
            ></label>
            <template v-if="action==='return'">
              <label>返回结果<select
                v-model="edit.conclusion"
                required
              ><option value="QUALIFIED">合格</option><option value="DOWNGRADED">降级使用</option><option value="SCRAPPED">报废</option></select></label>
              <label>确认标识<select
                v-model="edit.label"
                required
              ><option
                v-for="(v,k) in labels"
                :key="k"
                :value="k"
              >{{ v }}</option></select></label>
            </template>
            <label v-else>结论<select
              v-model="edit.conclusion"
              required
            ><option value="PASS">合格</option><option value="FAIL">不合格</option><option value="CONDITIONAL">有条件使用，待复检</option></select></label>
            <label v-if="kind==='SE_INSPECTION'">安全等级<input
              v-model.trim="edit.grade"
              maxlength="10"
            ></label>
            <label>报告或证书编号<input v-model.trim="edit.reportNo"></label>
            <label>报告原件<input
              type="file"
              accept=".pdf,.png,.jpg,.jpeg"
              @change="file"
            ></label>
            <label>报告下次日期<input
              v-model="edit.nextDue"
              type="date"
            ></label>
            <template v-if="kind==='SV_CALIBRATION'">
              <label>整定 MPa<input
                v-model="edit.setPressure"
                required
                type="number"
                step="any"
              ></label>
              <label>开启 MPa<input
                v-model="edit.openingPressure"
                required
                type="number"
                step="any"
              ></label>
              <label>回座 MPa<input
                v-model="edit.reseatPressure"
                required
                type="number"
                step="any"
              ></label>
              <label>密封试验<select
                v-model="edit.sealTest"
                required
              ><option value="PASS">合格</option><option value="FAIL">不合格</option></select></label>
              <label>铅封号<input
                v-model="edit.sealNo"
                required
              ></label>
            </template>
            <template v-if="kind==='INST_CALIBRATION'">
              <fieldset
                v-for="(p,i) in points"
                :key="i"
              >
                <legend>校验点 {{ i+1 }}</legend>
                <label>标准值<input
                  v-model="p.standard"
                  type="number"
                  step="any"
                  required
                ></label>
                <label>校前<input
                  v-model="p.before"
                  type="number"
                  step="any"
                  required
                ></label>
                <label>校后<input
                  v-model="p.after"
                  type="number"
                  step="any"
                  required
                ></label>
                <label>允许误差<input
                  v-model="p.tolerance"
                  type="number"
                  min="0"
                  step="any"
                  required
                ></label>
              </fieldset>
              <button
                type="button"
                @click="points.push({standard:'',before:'',after:'',tolerance:''})"
              >
                增加测点
              </button>
            </template>
          </template>
          <label>检查内容、发现问题或整改依据<textarea
            v-model.trim="edit.findings"
            maxlength="500"
          /></label>
          <button>确认{{ actions[action] }}</button><button
            type="button"
            @click="choose('')"
          >
            取消
          </button>
        </form>
      </fieldset>
      <div
        v-if="validity?.certificateVersion"
        class="label"
      >
        <strong>{{ selected.code }} · {{ selected.definition?.meter?.number }}</strong>
        <p>证书 {{ validity.certificateNo }}　原标识 {{ labels[validity.label??''] }}</p>
        <p>{{ validity.validFrom }} 至 {{ validity.validUntil }}　核对日 {{ date }}　{{ validity.reason }}</p>
        <button @click="printLabel">
          打印本次核对标识
        </button>
      </div>
      <h2>历次办理与证书原件</h2>
      <article
        v-for="v in history?.versions"
        :key="v.id"
      >
        第 {{ v.revision }} 版 · {{ actions[v.action??""] }} · {{ v.recordedAt }} · {{ v.data?.conclusion }} {{ v.data?.findings }}
        <strong v-if="v.data?.label">{{ labels[v.data.label] }}　{{ v.data?.reportNo }}　有效期至 {{ v.data.nextDue??"未注明" }}</strong>
        <a
          v-if="v.data?.fileId"
          :href="'/api/v1/file/files/'+v.data.fileId+'/content'"
        >查原件</a>
        <details><summary>原始参数与办理人</summary>{{ v.actor }}　{{ v.data?.agency }}　{{ v.data?.date }}　{{ v.data?.grade }}　{{ v.data?.measurements }}</details>
      </article>
    </section>
  </main>
</template>
<style scoped>
main{padding:20px;font-size:14px}header,form,nav,fieldset{display:flex;align-items:center;gap:12px;flex-wrap:wrap}
header,form,nav,article{padding:10px 0;border-bottom:1px solid #d3dce3}fieldset{border:1px solid #afbdc9;margin:12px 0}
label{display:flex;align-items:center;gap:6px;flex-wrap:wrap}input,button,select,textarea{padding:7px;border:1px solid #9aabba;background:white;color:inherit;max-width:100%}
button,summary{cursor:pointer}h1{font-size:22px;margin:0 auto 0 0}h2{font-size:16px}a{margin-right:16px}
.scroll{overflow:auto;max-height:43vh}table{width:100%;border-collapse:collapse;font-variant-numeric:tabular-nums}
th,td{padding:8px;text-align:left;border-block-end:1px solid #d7e0e8}td button{border:0;text-decoration:underline;background:transparent}
th{background:#eff3f6;position:sticky;top:0;white-space:nowrap}.chosen{background:#e3eef7}.late,[role=alert]{color:#a12d20}article{overflow-wrap:anywhere}
.label{border:1px solid currentColor;padding:12px;max-width:440px}
@media print{.labelOnly>:not(section),.labelOnly>section>:not(.label),.label button{display:none}form,header button,nav,fieldset,a{display:none}.scroll{overflow:visible;max-height:none}}
</style>
