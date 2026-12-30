<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useRoute } from "vue-router";
import type { components } from "@/api/generated/schema";
import { rawRequest } from "@/api/client";
import { ApiError,errorMessage } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";
import ProfessionalPlan from "./ProfessionalPlan.vue";
import ProfessionalForm from "./ProfessionalForm.vue";
import { kinds,label,dateTime,numeric } from "./professional";
type M=components["schemas"];
const root="/api/v1/specialty/records";
const route=useRoute(), auth=useAuthStore();
const board=ref<M["SpecBoard"]>(),detail=ref<M["SpecDetail"]>();
const selected=computed(()=>detail.value?.file), plan=computed(()=>selected.value?.plan);
const rows=computed(()=>board.value?.rows?.filter(f=>(!kind.value||f.plan?.kind===kind.value)
  &&[f.equipmentCode,f.equipmentName,f.plan?.code,f.plan?.part,f.id].join(" ").toLowerCase().includes(search.value.trim().toLowerCase()))??[]);
const equipmentDue=computed(()=>{
  const f=selected.value;
  if(f?.plan?.kind!=="TML")return;
  return board.value?.rows?.filter(x=>x.plan?.kind==="TML"&&x.installation===f.installation&&x.plan?.equipment===f.plan?.equipment)
    .flatMap(x=>x.due?[x.due]:[]).sort()[0];
});
const action=ref(""),kind=ref(""),search=ref(""),message=ref(""),asOf=ref(""),batch=ref("");
const creating=ref(false),busy=ref(false),failed=ref(false);
let epoch=0, previous="", key="", proof:File|undefined,attachment="";
function op(data:unknown){
  const next=JSON.stringify(data);
  if(next!==previous){key=crypto.randomUUID();previous=next;}
  return key;
}
function clear(){
  creating.value=false;action.value="";proof=undefined;attachment="";detail.value=undefined;
}
async function run(fn:(active:()=>boolean)=>Promise<void>){
  if(busy.value)return;
  busy.value=true;message.value="";failed.value=false;
  const token=epoch,active=()=>token===epoch;
  try{await fn(active);}catch(e){
    if(active()){
      failed.value=true;message.value=errorMessage(e);
      if(e instanceof ApiError&&[401,403,404].includes(e.status)){clear();board.value=undefined;}
    }
  }finally{if(active())busy.value=false;}
}
function post<T>(url:string,body:unknown){
  return rawRequest<T>(url,{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify(body)});
}
async function load(active:()=>boolean){
  const at=asOf.value?"?at="+encodeURIComponent(new Date(asOf.value+"+08:00").toISOString()):"";
  const data=await rawRequest<M["SpecBoard"]>(root+at,{method:"GET",cache:"no-store"});
  if(active())board.value=data;
}
async function open(active:()=>boolean,id?:string){
  if(!id)return;
  const data=await rawRequest<M["SpecDetail"]>(root+"/"+encodeURIComponent(id),{method:"GET",cache:"no-store"});
  if(active()){clear();detail.value=data;}
}
function reload(){return run(async active=>{const id=selected.value?.id;clear();await load(active);if(active())await open(active,id);});}
watch([()=>auth.user,()=>route.params.id],()=>{
  epoch++;busy.value=false;clear();board.value=undefined;batch.value="";previous="";search.value="";
  void run(async active=>{await load(active);if(active()&&typeof route.params.id==="string")await open(active,route.params.id);});
},{immediate:true});
async function submit(body:M["SpecInput"]|M["SpecPlan"],file?:File){
  await run(async active=>{
    const url=creating.value?root:root+"/"+selected.value?.id+"/actions/"+action.value;
    if(file&&file!==proof){
      const data=new FormData();data.set("file",file);data.set("category","COMPLIANCE_REPORT");
      const saved=await rawRequest<{id:string}>("/api/v1/file/files",{method:"POST",body:data});
      if(!active())return;
      proof=file;attachment=saved.id;
    }
    const input=creating.value?{plan:body}:{...body,attachment:file?attachment:undefined};
    const result=await post<M["SpecDetail"]>(url,{...input,operation:op([url,input])});
    if(!active())return;
    clear();detail.value=result;message.value="已登记，当前版本 "+result.file?.version;previous="";
    await load(active);
  });
}
function upload(){
  return run(async active=>{
    const rows:M["SpecUpload"][]=JSON.parse(batch.value);
    if(!Array.isArray(rows)||!rows.length||rows.some(r=>!r.id||!r.input?.operation))throw new Error("请逐行提供档案和原始操作号");
    const results=await post<M["SpecReceipt"][]>(root+"/imports",rows);
    if(active()){batch.value="";clear();message.value="已回读 "+results.length+" 项检测记录";await load(active);}
  });
}
</script>
<template>
  <main class="records">
    <header>
      <h1>专业检测与定值</h1><RouterLink to="/specialty">
        检验与计量
      </RouterLink>
      <button
        :disabled="busy"
        @click="reload"
      >
        刷新原件
      </button>
      <button
        v-if="board?.availableActions?.length"
        class="primary"
        :disabled="busy"
        @click="clear();creating=true"
      >
        登记专业对象
      </button>
    </header>
    <p
      v-if="message"
      :class="{warn:failed}"
      role="status"
    >
      {{ message }}
    </p>
    <fieldset :disabled="busy">
      <ProfessionalPlan
        v-if="creating"
        :choices="board?.availableActions??[]"
        @save="submit"
        @cancel="clear"
      />
      <details>
        <summary>专业统计与投用试算</summary>
        <label>投用基准时刻（北京时间） <input
          v-model="asOf"
          type="datetime-local"
        ></label>
        <button @click="reload">
          按时刻读取
        </button>
        <p>按可见原件试算。缺投用证明、延期口径待定或没有分母时不出比率。焊口仅计首检。</p>
        <table>
          <thead><tr><th>指标</th><th>分组</th><th>分子</th><th>分母</th><th>待核</th><th>试算</th></tr></thead>
          <tbody>
            <tr
              v-for="r in board?.rates"
              :key="String(r.kind)+r.group"
            >
              <td>{{ label(r.kind) }}</td><td>{{ r.group }}</td>
              <td>{{ r.missing?"—":r.numerator }}</td><td>{{ r.denominator }}</td><td>{{ r.missing }}</td><td>{{ r.percent==null?"—":r.percent+"%" }}</td>
            </tr>
          </tbody>
        </table>
      </details>
      <details v-if="auth.can('specialty:compliance:execute')">
        <summary>导入外委测厚或密封点检测清单</summary>
        <p>粘贴 JSON 数组，每项含档案 id 与 input。填写 operation、version、observed、value、unit、instrument、agency、report、attachment、note，测厚另填 segment 和 method。重传沿用原操作号。</p>
        <textarea
          v-model="batch"
          rows="4"
          aria-label="外委检测清单"
        /><button
          :disabled="!batch.trim()"
          @click="upload"
        >
          整批登记
        </button>
      </details>
      <div
        v-if="!creating"
        class="layout"
      >
        <section>
          <header>
            <select
              v-model="kind"
              aria-label="专业筛选"
            >
              <option value="">
                全部专业
              </option>
              <option
                v-for="(name,code) in kinds"
                :key="code"
                :value="code"
              >
                {{ name }}
              </option>
            </select>
            <input
              v-model="search"
              type="search"
              placeholder="设备、位号、专业编号"
              aria-label="筛选对象"
            ><span>{{ rows.length }} 项</span>
          </header>
          <table>
            <thead><tr><th>专业对象</th><th>设备与部位</th><th>下次日期</th><th>状态</th></tr></thead>
            <tbody>
              <tr
                v-for="r in rows"
                :key="r.id"
                :class="{current:r.id===selected?.id}"
              >
                <td>
                  {{ label(r.plan?.kind) }}<br><button @click="run(active=>open(active,r.id))">
                    {{ r.plan?.code }}
                  </button>
                </td>
                <td>{{ r.equipmentCode }}<br>{{ r.plan?.part }}</td><td>{{ r.due??"—" }}</td>
                <td :class="{warn:r.alert||r.result==='FAIL'}">
                  {{ label(r.status) }}<br>{{ label(r.result) }}
                </td>
              </tr>
            </tbody>
          </table>
          <p v-if="!rows.length">
            {{ busy?"正在读取专业档案":"当前范围没有匹配记录" }}
          </p>
        </section>
        <article v-if="selected&&plan">
          <header><h2>{{ plan.code }} · {{ label(plan.kind) }}</h2><span>第 {{ selected.version }} 版</span></header>
          <p>{{ selected.equipmentName }} · {{ plan.part }} · {{ plan.basis }}</p>
          <p>档案 {{ selected.id }}<br>设备 {{ plan.equipment }} · {{ plan.agency||"自行执行" }}</p>
          <p
            v-if="selected.finding"
            class="warn"
          >
            {{ selected.finding }} {{ selected.suggestion }}
          </p>
          <p v-if="selected.order">
            整改工单 {{ selected.order }}
          </p>
          <p v-if="selected.backlog">
            停机待办 {{ selected.backlog }}
          </p>
          <p v-if="selected.firstDue">
            首次修复期限 {{ selected.firstDue }} · 完成期限 {{ selected.finalDue }} · 复测合格 {{ selected.repaired??"待复测" }}
          </p>
          <p v-if="selected.number">
            单号 {{ selected.number }} {{ selected.approvalOpinion }}
          </p>
          <p v-if="selected.setting||selected.proposed">
            当前定值 {{ selected.setting??"未生效" }} · 拟变更 {{ selected.proposed??"—" }} {{ selected.reason }}
          </p>
          <p v-if="selected.moc">
            <RouterLink :to="'/moc/mocs/'+selected.moc">
              变更 {{ selected.mocNumber }}
            </RouterLink> · 来源版 {{ selected.originVersion }} · 记录的变更版 {{ selected.mocVersion }}
          </p>
          <p v-if="selected.license">
            许可证 {{ selected.license }} · 有效期 {{ selected.licenseUntil }} · {{ label(selected.radiationStatus) }}
          </p>
          <p v-if="selected.source">
            委托来源 {{ selected.source }} · 第 {{ selected.sourceVersion }} 版 · {{ selected.method }} {{ selected.ratio }}% · {{ selected.standard }} · 返修 {{ selected.repairs }} 次
          </p>
          <p v-if="equipmentDue">
            本次安装各测点最早到期 {{ equipmentDue }}
          </p>
          <p v-if="plan.kind==='TML'">
            {{ plan.segment }} / {{ plan.method }} · 原始 {{ plan.original }} · 允许下限 {{ plan.minimum }} {{ plan.unit }}
          </p>
          <div class="line">
            <button
              v-for="a in detail?.availableActions"
              :key="a"
              @click="action=a"
            >
              {{ label(a) }}
            </button>
          </div>
          <ProfessionalForm
            v-if="action"
            :key="action"
            :file="selected"
            :action="action"
            @submit="submit"
            @cancel="action=''"
          />
          <h3>办理记录与报告原件</h3>
          <section
            v-for="entry in detail?.history"
            :key="entry.id"
            class="entry"
          >
            <strong>第 {{ entry.version }} 版 · {{ label(entry.action) }} · {{ label(entry.snapshot?.status) }}</strong>
            <p>{{ dateTime(entry.input?.observed??entry.at) }} · {{ entry.input?.note??entry.snapshot?.approvalOpinion }}</p>
            <p v-if="entry.input?.value!=null">
              {{ entry.input.point }} {{ entry.input.value }} {{ entry.input.unit }}　{{ entry.snapshot?.plan?.segment }}
              {{ entry.input.swell!=null?"鼓胀 "+entry.input.swell:"" }} · {{ label(entry.snapshot?.result) }}
            </p>
            <p v-if="entry.input?.person">
              人员 {{ entry.input.person }} {{ entry.input.grade }}
            </p>
            <p v-if="entry.input?.instrument">
              计量项目 {{ entry.input.instrument }} · 证书版本 {{ entry.snapshot?.certificate }}
            </p>
            <p v-if="entry.snapshot?.setting||entry.input?.setting">
              定值 {{ entry.snapshot?.setting??"待生效" }}　{{ entry.input?.setting }} {{ entry.snapshot?.mocNumber }}
            </p>
            <template v-if="entry.action==='record'||entry.action==='recheck'">
              <p
                v-for="item in entry.snapshot?.tests"
                :key="item.item"
              >
                {{ item.item }}　{{ item.reading }} {{ item.unit }}　{{ item.passed?"合格":"不合格" }}
              </p>
              <p
                v-for="(ok,i) in entry.input?.checks"
                :key="i"
              >
                {{ plan.checklist?.[i] }}　{{ ok?"合格":"不合格" }}
              </p>
              <p v-if="entry.snapshot?.trend">
                短期 {{ numeric(entry.snapshot.trend.shortRate) }} · 长期 {{ numeric(entry.snapshot.trend.longRate) }} {{ entry.input?.unit }}/年 · 剩余寿命 {{ numeric(entry.snapshot.trend.life) }} 年
              </p>
              <p v-else-if="plan.kind==='TML'">
                缺少可比测次，保留本次读数。
              </p>
            </template>
            <a
              v-if="entry.input?.attachment"
              :href="'/api/v1/file/files/'+entry.input.attachment+'/content'"
            >查看原件 {{ entry.input.report }}</a>
            <small>入账 {{ dateTime(entry.at) }} · {{ entry.operator??"审批回执" }} · {{ entry.id }}</small>
          </section>
        </article>
        <article v-else>
          <h2>检测历史</h2><p>从清单选择专业编号，查看检测数据、变更原件和整改进度。</p>
        </article>
      </div>
    </fieldset>
  </main>
</template>
<style scoped>
.records{color:var(--el-text-color-primary,#202934);padding:20px;line-height:1.55;overflow-wrap:anywhere}
fieldset{border:0;margin:0;padding:0;min-width:0}
h1,h2,h3{font-size:18px;margin:0 0 8px}h1{font-size:22px;margin-right:auto}
header,.records :deep(.line),.records :deep(footer){display:flex;flex-wrap:wrap;align-items:center;gap:8px;margin:10px 0}
.layout{display:grid;grid-template-columns:minmax(380px,1fr) minmax(330px,1fr);gap:24px}
article{border-left:1px solid #ccd2d9;padding-left:20px}
table{border-collapse:collapse;width:100%;font-variant-numeric:tabular-nums}
th,td,details,.entry{border-bottom:1px solid #dce0e5;text-align:left;padding:9px 6px}
th,.current,.records :deep(form){background:#f3f5f7}summary{cursor:pointer}
.records :deep(.inputs){display:grid;grid-template-columns:repeat(auto-fit,minmax(170px,1fr));gap:10px;padding:14px;margin:14px 0}
.records :deep(.inputs > :is(h2,h3,section,footer)){grid-column:1/-1}
.records :deep(label){display:grid;gap:4px;font-size:14px}
.records :deep(input),.records :deep(select),.records :deep(button),.records :deep(textarea){border:1px solid #aab3be;border-radius:3px;min-width:0;padding:7px;background:white;color:inherit;font:inherit}
.records :deep(button:not(:disabled)){cursor:pointer}.records :deep(button.primary){background:#263746;color:white}
.records :deep(button:disabled){opacity:.6}.records :deep(.line input){width:90px}
.entry p{margin:5px 0}.entry small{display:block;color:#53606c}.warn{color:#9a3412}
@media(max-width:1050px){.layout{grid-template-columns:1fr}article{border:0;padding:0}}
</style>
