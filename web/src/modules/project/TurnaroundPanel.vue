<script setup lang="ts">
import { requireImportWorkbook, requireOriginal } from "@/modules/imports/workbook-download";
import { computed, ref, watch, onBeforeUnmount } from "vue";
import type { components } from "@/api/generated/schema";
import { downloadFile, rawRequest, uploadFile } from "@/api/client";
import { errorMessage } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";
import TurnaroundForm from "./TurnaroundForm.vue";
import { actions, sections, word } from "./turnaround";
type S=components["schemas"];
const props=defineProps<{detail:S["ProjectView"];busy:boolean}>();
const emit=defineEmits<{changed:[]}>();
const auth=useAuthStore();
const project=computed(()=>props.detail.file);
const board=ref<S["TurnaroundBoard"]>();
const d=computed(()=>board.value?.data);
const net=computed(()=>board.value?.network);
const summary=computed(()=>board.value?.summary);
const percent=(v?:number)=>v==null?"待核":v.toFixed(1)+"%";
const url=computed(()=>"/api/v1/project/projects/"+project.value?.id+"/turnaround");
const name=(id?:string)=>props.detail.orders?.find(v=>v.id===id)?.no??id;
const action=ref(""),message=ref(""),panelBusy=ref(false);
const options=computed(()=>Object.entries(sections).map(([title,keys])=>({title,keys:keys.filter(k=>board.value?.availableActions?.includes(k))})).filter(v=>v.keys.length));
const bars=computed(()=>(d.value?.tasks??[]).map(t=>{
  const window=net.value?.windows?.[t.order??""];
  const x=project.value?.items?.find(i=>i.id===t.item);
  const days=net.value?.days||1;
  return { ...t, window, x, start:(window?.earliest??0)*100/days, span:(t.days??0)*100/days };
}));
const hazards=ref<S["HazardView"][]>();
const hazardBusy=ref(false),hazardError=ref("");
async function readHazards(){
  if(hazardBusy.value||!auth.can("hazard:hazard:view"))return;
  const current=epoch;
  hazardBusy.value=true;hazards.value=undefined;hazardError.value="";
  try{
    const result=await rawRequest<S["HazardDesk"]>("/api/v1/hazard/hazards",{method:"GET",cache:"no-store",signal:controller.signal});
    if(current!==epoch||!auth.can("hazard:hazard:view"))return;
    const equipment=new Set([project.value?.equipment,...(project.value?.items??[]).map(x=>x.equipment)]);
    hazards.value=(result.reports??[]).filter(v=>v.equipmentId&&equipment.has(v.equipmentId));
  }catch(e){if(current===epoch)hazardError.value=errorMessage(e);}
  finally{if(current===epoch)hazardBusy.value=false;}
}
const controller=new AbortController();
let epoch=0, previous="", key="", local:File|undefined, fileId:string|undefined, stamp="";
onBeforeUnmount(()=>{epoch++;controller.abort()});
watch(()=>[project.value?.id,project.value?.version],async()=>{
  const n=++epoch;
  board.value=undefined;action.value="";panelBusy.value=true;
  hazards.value=undefined;hazardBusy.value=false;hazardError.value="";
  try {
    const result=await rawRequest<S["TurnaroundBoard"]>(url.value,{method:"GET",cache:"no-store",signal:controller.signal});
    if(n!==epoch)return;
    if(result.project!==project.value?.id||result.version!==project.value?.version)throw new Error("项目已换版，请重新读取。");
    board.value=result;
  } catch(e){if(n===epoch)message.value=errorMessage(e);}
  finally{if(n===epoch)panelBusy.value=false;}
},{immediate:true});
async function save(input:S["TurnaroundInput"],credential:string,file?:File){
  if(panelBusy.value||props.busy||!board.value?.availableActions?.includes(action.value))return;
  const n=epoch,op=action.value;
  panelBusy.value=true;message.value="";
  try {
    if(file){
      if(file!==local||!fileId){
        const uploaded=await uploadFile(file,["finding","blind-update","issue"].includes(op)?"PHOTO":"PROJECT_DOC");
        if(!uploaded.id)throw new Error("缺少文件回执");
        fileId=uploaded.id;local=file;
      }
      input.file=fileId;
    }
    if(n!==epoch)return;
    const plain=JSON.stringify({...input,version:board.value.version},(_,v)=>v===""?undefined:v);
    if(previous!==op+plain){previous=op+plain;key=crypto.randomUUID();stamp=new Date().toISOString();}
    if(["check","finding","blind-update","daily"].includes(op))input.observed=stamp;
    const response=await rawRequest<S["TurnaroundBoard"]>(url.value+"/actions/"+op,{method:"POST",
      headers:{"Content-Type":"application/json","Idempotency-Key":key,...(credential?{"X-Reauth":credential}:{})},
      body:JSON.stringify({...input,version:board.value.version},(_,v)=>v===""?undefined:v)});
    if(n!==epoch)return;
    if(response.project!==board.value.project||(response.version??-1)<=(board.value.version??0))throw new Error("回执不匹配");
    previous="";action.value="";local=undefined;fileId=undefined;
    message.value=actions[op]+"已回读 · 第 "+response.version+" 版";
    emit("changed");
  }catch(e){if(n===epoch)message.value=errorMessage(e);}
  finally{if(n===epoch)panelBusy.value=false;}
}
async function demand(){
  const current=epoch;
  try{await downloadFile(url.value+"/spare-demand","大修备件需求.xlsx",{signal:controller.signal,stillCurrent:()=>current===epoch&&!controller.signal.aborted,validate:requireImportWorkbook});}
  catch(e){if(current===epoch)message.value=errorMessage(e);}
}
function exportBlinds(){
  const rows=(d.value?.blinds??[]).map(({spec:v,state,confirmedBy})=>[
    v?.code,v?.location,v?.pipe,v?.specification,v?.material,v?.medium,v?.temperature,v?.pressure,
    v?.installer,v?.remover,word(state),confirmedBy?"已确认":"待确认",
  ]);
  rows.unshift(["编号","位置 ID","管线号","规格","材质","介质","温度及单位","压力及单位","加装人 ID","拆除人 ID","状态","复位确认"]);
  const cell=(v:unknown)=>{
    const text=String(v??"").replace(/[\r\n\t]/g," ");
    return /^\s*[=+@-]/.test(text)?"'"+text:text;
  };
  const data=rows.map(row=>row.map(cell).join("\t")).join("\r\n");
  const link=document.createElement("a");
  link.href=URL.createObjectURL(new Blob(["\ufeff",data],{type:"text/tab-separated-values;charset=utf-8"}));
  link.download="盲板清单.tsv";
  link.click();
  setTimeout(()=>URL.revokeObjectURL(link.href),1000);
}
async function documentFile(id?:string,title?:string){
  if(!id)return;
  const current=epoch;
  try{
    await downloadFile("/api/v1/file/files/"+encodeURIComponent(id)+"/content",title||"移交原件",{
      signal:controller.signal,stillCurrent:()=>current===epoch&&!controller.signal.aborted,validate:requireOriginal,
    });
  }catch(e){if(current===epoch)message.value=errorMessage(e);}
}
</script>

<template>
  <section
    class="turnaround"
    data-page="project.overhaul.board"
  >
    <h2>{{ project?.settings?.turnaround?"停工大修调度":"竣工验收与移交" }}</h2>
    <p role="status">
      {{ message }}
    </p>
    <template v-if="board && d">
      <p>第 {{ board.version }} 版　更新于 {{ board.refreshed }}　计划 {{ summary?.planDays }} 天　实际 {{ summary?.actualDays??"待核" }} 天　工期偏差 {{ summary?.deviation??"待核" }} 天</p>
      <p
        v-for="warning in board.warnings"
        :key="warning"
        class="attention"
      >
        {{ warning }}
      </p>
      <nav
        v-for="group in options"
        :key="group.title"
      >
        <strong>{{ group.title }}</strong>
        <button
          v-for="op in group.keys"
          :key="op"
          :aria-pressed="action===op"
          :disabled="panelBusy||props.busy"
          @click="action=op;message=''"
        >
          {{ actions[op] }}
        </button>
      </nav>
      <TurnaroundForm
        v-if="action"
        :key="action"
        :op="action"
        :board="board"
        :detail="detail"
        :busy="panelBusy||props.busy"
        @save="save"
        @close="action=''"
      />
      <template v-if="project?.settings?.turnaround">
        <h3>项目库 · {{ d.frozen?"已冻结":"筹备中" }}</h3>
        <p>冻结 {{ d.baseline }} 项　批准并生效 {{ d.applied }} 项　范围变更率 {{ percent(summary?.changeRate) }}　完工 {{ summary?.completed }} 项</p>
        <table>
          <thead><tr><th>来源与条目</th><th>专业</th><th>预估（元）</th><th>评审意见</th><th>状态</th></tr></thead>
          <tbody>
            <tr
              v-for="l in d.pool"
              :key="l.id"
            >
              <td>{{ word(l.kind) }} · {{ l.title }}<br>{{ l.source }} {{ l.sourceVersion }}</td>
              <td>{{ l.specialty }}</td><td>{{ l.cost }}</td><td>{{ l.opinion }}</td><td>{{ l.status==='REMOVED'?'已删减':word(l.status) }}</td>
            </tr>
          </tbody>
        </table>
        <p
          v-for="v in d.decisions"
          :key="v.approval"
        >
          {{ v.at }}　{{ word(v.action) }} {{ d.pool?.find(l=>l.id===v.line)?.title }}　{{ v.reason }}　{{ word(v.outcome) }}　{{ v.approval }}
        </p>
        <button
          v-if="project.items?.some(x=>x.backlog)"
          @click="demand"
        >
          导出已纳入待办的备件需求
        </button>
        <p
          v-for="v in d.resources"
          :key="v.id"
        >
          {{ word(v.kind) }} · {{ v.title }} × {{ v.quantity }}　{{ v.note }}　{{ v.file }}
        </p>
        <h3>网络计划 · {{ net?.days }} 天</h3>
        <p>计划 {{ percent(net?.total?.planned) }}　实际 {{ percent(net?.total?.actual) }}　偏差 {{ percent(net?.total?.deviation) }}　粗线表示关键路径</p>
        <p
          v-for="(g,k) in net?.groups"
          :key="k"
        >
          {{ k }} · {{ percent(g.actual) }}　计划 {{ percent(g.planned) }}
        </p>
        <table v-if="bars.length">
          <thead><tr><th>工单与分组</th><th>计划与实际</th><th>最早 / 最晚开工日</th><th>浮动天数</th></tr></thead>
          <tbody>
            <tr
              v-for="t in bars"
              :key="t.order"
            >
              <td>
                {{ t.group }} · {{ t.x?.title }}<br>
                <RouterLink :to="'/maint/work-orders/'+t.order">
                  {{ name(t.order) }}
                </RouterLink>
                <strong
                  v-if="net?.delayed?.includes(t.order??'')"
                  class="attention"
                >　关键滞后</strong>
              </td>
              <td class="gantt">
                <div
                  :class="{critical:t.window?.slack===0}"
                  :style="{marginLeft:t.start+'%',width:t.span+'%'}"
                >
                  <i :style="{width:t.x?.percent+'%'}" />
                </div>{{ t.x?.percent }}%
              </td>
              <td>{{ (t.window?.earliest??0)+1 }} / {{ (t.window?.latest??0)+1 }}</td><td>{{ t.window?.slack }}</td>
            </tr>
          </tbody>
        </table>
        <p
          v-for="e in d.edges"
          :key="String(e.from)+e.to+e.relation"
        >
          {{ name(e.from) }} → {{ name(e.to) }}　{{ e.relation==="SS"?"开始后开始":"完成后开始" }}　延迟 {{ e.lag }} 天
        </p>
        <details>
          <summary>日报及调度会记录</summary>
          <p
            v-for="v in d.daily"
            :key="v.received"
          >
            {{ v.day }} · {{ name(v.order) }} · {{ v.percent }}%　{{ v.content }}　受理于 {{ v.received }}
          </p>
          <p
            v-for="v in d.meetings"
            :key="v.at"
          >
            {{ v.at }}　{{ v.record }}
          </p>
        </details>
        <nav>
          <RouterLink
            v-if="auth.can('contractor:entry:apply')"
            :to="{path:'/contractor/entries',query:{project:project.id}}"
          >
            批量入厂申请
          </RouterLink>
          <RouterLink
            v-if="auth.can('hazard:hazard:report')"
            to="/hazard/my-reports"
          >
            登记现场隐患
          </RouterLink>
        </nav>
        <section v-if="auth.can('hazard:hazard:view')">
          <button
            :disabled="hazardBusy"
            @click="readHazards"
          >
            读取所涉设备隐患
          </button>
          <p
            v-if="hazardError"
            role="alert"
          >
            {{ hazardError }}
          </p>
          <p v-if="hazards">
            可见记录 {{ hazards.length }} 条，仅按实物关联，不计入项目问题统计。
          </p>
          <p
            v-for="v in hazards"
            :key="v.id"
          >
            <RouterLink :to="'/hazard/hazards/'+v.id">
              {{ v.no }}
            </RouterLink>　{{ v.foundAt }}　{{ v.description }}
          </p>
        </section>
        <h3>盲板清单</h3>
        <button
          v-if="d.blinds?.length"
          @click="exportBlinds"
        >
          导出盲板清单
        </button>
        <details
          v-for="b in d.blinds"
          :key="b.id"
        >
          <summary>{{ b.spec?.code }}　{{ b.spec?.pipe }}　{{ word(b.state) }}　{{ b.confirmedBy?"已确认":"待确认" }}</summary>
          <p>{{ b.spec?.location }}　{{ b.spec?.specification }}　{{ b.spec?.material }}　{{ b.spec?.medium }}　{{ b.spec?.temperature }}　{{ b.spec?.pressure }}</p>
          <p>加装 {{ b.spec?.installer }}　拆除 {{ b.spec?.remover }}　{{ b.basis }}</p>
          <p
            v-for="v in b.history"
            :key="v.received"
          >
            {{ v.observed }}　{{ word(v.state) }}　{{ v.note }}　照片 {{ v.photo }}
          </p>
        </details>
      </template>
      <h3>工单控制点与分项验收</h3>
      <div
        v-for="x in project?.items"
        :key="x.id"
      >
        <strong>{{ x.title }}</strong>　完工凭据 {{ x.completion??"待验收" }}　分项 {{ d.accepted?.[x.id??""]?.opinion??"待验收" }}
        <p
          v-for="p in board.controls?.[x.order??'']"
          :key="p.id"
          :class="{attention:p.kind==='H'&&p.result!=='PASSED'}"
        >
          {{ p.kind }} · {{ p.title }}　{{ word(p.result) }}　{{ p.proof }}
        </p>
        <p
          v-for="k in d.requirements?.[x.id??'']"
          :key="k"
        >
          {{ k }}　{{ d.evidence?.[x.id??""]?.[k]?.reportNo??"待核专业报告" }}
        </p>
      </div>
      <template v-if="project?.settings?.needsPssr">
        <h3>开车前安全审查 · {{ word(d.pssr) }} {{ d.reviewNumber }}</h3>
        <p>{{ d.opinion }}　审批依据 {{ d.approvalProof??"未取得" }}</p>
        <p
          v-for="c in d.checks"
          :key="c.id"
        >
          {{ c.category }} · {{ c.title }}　{{ word(c.result) }}　{{ c.note }}
        </p>
      </template>
      <h3>问题与遗留 · 安全 {{ summary?.safety }} 项　质量 {{ summary?.quality }} 项　未关闭 {{ summary?.carried }} 项</h3>
      <details
        v-for="i in d.issues"
        :key="i.id"
      >
        <summary>{{ word(i.kind) }}　{{ i.task }}　{{ i.check?(i.before?"开车前必改":"开车后整改"):"调度会" }}　{{ i.closedBy?"已复查":"待关闭" }}</summary>
        <p>
          责任人 {{ i.owner }}　期限 {{ i.due }}　措施 {{ i.measure }}　<RouterLink
            v-if="i.order"
            :to="'/maint/work-orders/'+i.order"
          >
            查看整改工单
          </RouterLink>　凭据 {{ i.proof }}
        </p>
        <p
          v-for="r in i.log"
          :key="r.at"
        >
          {{ r.at }}　{{ r.content }}
        </p>
      </details>
      <h3>资料与设备移交</h3>
      <p>试车 {{ d.trial?.record??"待登记" }}　竣工验收 {{ d.acceptance?.record??"待验收" }}　移交 {{ d.handover?.record??"待移交" }}</p>
      <p
        v-for="k in d.required"
        :key="k"
      >
        {{ k }} · {{ d.documents?.filter(v=>v.category===k).map(v=>v.title).join("、")||"缺项" }}
      </p>
      <p
        v-for="v in d.documents"
        :key="v.file"
      >
        {{ v.category }}　{{ v.title }}　<RouterLink :to="'/asset/equipments/'+v.equipment">
          设备档案
        </RouterLink>　<button @click="documentFile(v.file,v.title)">
          下载移交原件
        </button>
      </p>
      <p
        v-for="v in d.assets"
        :key="v.id"
      >
        {{ v.input?.name }}　{{ v.confirmedBy?"已确认":"待确认" }}　复核 {{ v.review??"待申请" }}
        <RouterLink
          v-if="v.equipment"
          :to="'/asset/equipments/'+v.equipment"
        >
          {{ v.code }} · 查看建档和标签
        </RouterLink>
      </p>
      <p
        v-for="(id,e) in d.retired"
        :key="e"
      >
        原设备 {{ e }}　报废申请 {{ id }}
      </p>
      <p>预算 {{ summary?.costs?.budget??"待核" }} 元　原式实际 {{ summary?.costs?.actual??"待核" }} 元　排重试算 {{ summary?.costs?.trial??"待核" }} 元　设计变更 {{ summary?.changes }} 项　已批签证 {{ summary?.approvedVisas }} 项</p>
      <p
        v-for="v in project?.contracts"
        :key="v.id"
      >
        {{ v.winner }}　{{ d.contractors?.[v.id??""]??"待评价" }}
      </p>
      <p
        v-for="(value,k) in d.evaluationNotes"
        :key="k"
      >
        {{ k }}　{{ value }}
      </p>
      <p v-if="d.evaluation">
        {{ d.evaluation.record }}
      </p>
    </template>
  </section>
</template>

<style scoped>
.turnaround{border-top:2px solid #213f54;margin-top:18px;overflow-x:auto}
.turnaround h3{border-bottom:1px solid #b8c2c9;padding-bottom:5px}
.turnaround nav{display:flex;align-items:center;flex-wrap:wrap;gap:6px;margin-bottom:8px}
.attention{color:#922f20}
.gantt{min-width:200px;width:40%}
.gantt div{background:#d6dde1;height:8px}
.gantt .critical{border-block:2px solid #213f54}
.gantt i{display:block;background:#485c69;height:100%}
</style>
