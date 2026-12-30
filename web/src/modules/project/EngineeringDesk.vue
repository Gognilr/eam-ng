<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { rawRequest } from "@/api/client";
import { ApiError, errorMessage } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";
import type { components } from "@/api/generated/schema";
import ApplicationForm from "./ApplicationForm.vue";
import TurnaroundPanel from "./TurnaroundPanel.vue";
import ProjectEvidence from "./ProjectEvidence.vue";
import ChangeEvidence from "./ChangeEvidence.vue";
import { names, label } from "./labels";

type S=components["schemas"];
const route=useRoute(), router=useRouter(), auth=useAuthStore();
const moc=computed(()=>route.name==="moc.moc.list");
const base=computed(()=>moc.value?"/moc/mocs":"/project/projects");
const path=computed(()=>"/api/v1"+base.value);
const register=ref<S["ProjectBoard"]>(), changes=ref<S["MocBoard"]>();
const project=ref<S["ProjectView"]>(), change=ref<S["MocView"]>();
const current=computed(()=>project.value??change.value);
const file=computed(()=>current.value?.file);
const board=computed(()=>changes.value??register.value);
const find=ref(""), action=ref(""), busy=ref(false), message=ref(""), receipt=ref("");
const rows=computed(()=>(board.value?.rows??[]).filter(f=>[f.title,f.number,label(f.status),f.type].join(" ").includes(find.value.trim())));
let epoch=0,key="",last="";
function clear(){project.value=undefined;change.value=undefined;register.value=undefined;changes.value=undefined;action.value="";}
async function load(write?:object){
  if(busy.value)return;
  const n=epoch;
  busy.value=true;message.value="";
  try{
    const id=String(route.params.id??""), order=route.query.order;
    if(write){
      const op=action.value;
      const config=op==="configure" || op==="template";
      const url=config?(moc.value?"/api/v1/moc/checklist-templates":"/api/v1/project/types")
        :op==="create"?path.value:path.value+"/"+id+"/actions/"+op;
      const body=JSON.stringify(config||op==="create"?write:{...write,version:file.value?.version},(_,v)=>v===""?undefined:v);
      if(last!==url+body){last=url+body;key=crypto.randomUUID();}
      const result=await rawRequest<S["ProjectView"]|S["MocView"]>(url,{method:config?"PUT":"POST",
        headers:{"Content-Type":"application/json","Idempotency-Key":key},body});
      if(n!==epoch)return;
      action.value="";key="";last="";
      receipt.value=config?"配置已保存":"已保存 "+result.file?.number+" · 第 "+result.file?.version+" 版";
      if(!config&&result.file?.id!==id){await router.push(base.value+"/"+result.file?.id);return;}
    }
    const get=<T,>(url:string)=>rawRequest<T>(url,{method:"GET",cache:"no-store"});
    const b=await get<S["MocBoard"]&S["ProjectBoard"]>(path.value);
    if(n!==epoch)return;
    if(moc.value)changes.value=b;else register.value=b;
    if(id||order){
      const detail=await get<S["MocView"]&S["ProjectView"]>(path.value+"/"+(id||"by-order/"+encodeURIComponent(String(order))));
      if(n!==epoch)return;
      if(order&&!id&&detail.file?.id){await router.replace(base.value+"/"+detail.file.id);return;}
      if(id!==detail.file?.id)throw new Error("回读的单据与选择项不符");
      if(moc.value)change.value=detail;else project.value=detail;
    }else if(route.query.backlog&&b.availableActions?.includes("create")&&!write)action.value="create";
  }catch(e){
    if(n!==epoch)return;
    message.value=errorMessage(e);
    if(e instanceof ApiError&&[401,403,404,409].includes(e.status)){clear();receipt.value="";}
  }finally{if(n===epoch)busy.value=false;}
}
watch([()=>route.fullPath,()=>auth.user],()=>{
  epoch++;clear();busy.value=false;find.value="";last="";receipt.value="";void load();
},{immediate:true});
</script>

<template>
  <main class="engineering">
    <header>
      <RouterLink
        v-if="route.params.id||route.query.order"
        :to="base"
      >
        返回台账
      </RouterLink>
      <h1>{{ file?.title || (moc ? "变更管理" : "工程项目") }}</h1>
      <button
        :disabled="busy"
        @click="action='';load()"
      >
        重新读取
      </button>
    </header>
    <p
      v-if="message"
      role="alert"
    >
      {{ message }}
    </p><p
      v-if="receipt"
      role="status"
    >
      {{ receipt }}
    </p>
    <template v-if="file">
      <p>{{ file.number }}　{{ label(file.status) }}　版本 {{ file.version }}　{{ file.type }}　{{ file.equipment||file.location }}</p>
      <p v-if="file.opinion">
        审批意见　{{ file.opinion }}
      </p>
      <RouterLink
        v-if="file.approval && router.hasRoute('approval-todo')"
        :to="{name:'approval-todo'}"
      >
        查看审批待办
      </RouterLink>
      <p v-if="file.sourceType">
        来源　{{ file.sourceType }}　{{ file.sourceId }} · 第 {{ file.sourceVersion }} 版
      </p>
      <RouterLink
        v-if="file.sourceType==='WO'"
        :to="'/maint/work-orders/'+file.sourceId"
      >
        查看原工单
      </RouterLink>
      <RouterLink
        v-if="file.sourceType==='PROJECT'"
        :to="'/project/projects/'+file.sourceId"
      >
        查看原项目
      </RouterLink>
      <RouterLink
        v-if="file.sourceType==='PM_BACKLOG'"
        :to="'/pm/backlog/'+file.sourceId"
      >
        查看原停机待办
      </RouterLink>
    </template>
    <nav>
      <button
        v-for="op in current?.availableActions??board?.availableActions"
        :key="op"
        :disabled="busy"
        :aria-pressed="action===op"
        @click="action=op;message='';receipt=''"
      >
        {{ op==='create'?(moc?'申请变更':'申报项目'):names[op]??op }}
      </button>
    </nav>
    <ApplicationForm
      v-if="action"
      :key="action"
      :moc="moc"
      :register="register"
      :changes="changes"
      :project="project"
      :change="change"
      :action="action"
      :busy="busy"
      @save="load"
      @cancel="action=''"
    />
    <ChangeEvidence
      v-if="change"
      :detail="change"
    />
    <TurnaroundPanel
      v-if="project?.file?.id"
      :key="project.file.id"
      :detail="project"
      :busy="busy"
      @changed="load()"
    />
    <ProjectEvidence
      v-if="project"
      :detail="project"
    />
    <section v-if="current">
      <h2>办理记录</h2>
      <ol>
        <li
          v-for="h in current.history"
          :key="h.revision"
        >
          第 {{ h.version }} 版　{{ label(h.action) }}　{{ h.at }}　{{ h.actor??"系统回执" }}
        </li>
      </ol>
    </section>
    <section v-if="!route.params.id">
      <label>筛选台账<input
        v-model="find"
        type="search"
        placeholder="编号、名称或阶段"
      ></label>
      <table>
        <thead><tr><th>编号与名称</th><th>类型</th><th>阶段</th><th>{{ moc?"分级":"里程碑" }}</th></tr></thead>
        <tbody>
          <tr
            v-for="r in rows"
            :key="r.id"
          >
            <td>
              <RouterLink :to="base+'/'+r.id">
                {{ r.number }}　{{ r.title }}
              </RouterLink>
            </td>
            <td>{{ changes?.types?.[r.type??'']??register?.types?.find(t=>t.code===r.type)?.name??r.type }}</td>
            <td>{{ label(r.status) }}</td><td>{{ 'level' in r?label(r.level):'milestones' in r?r.milestones?.length:'—' }}</td>
          </tr>
        </tbody>
      </table><p v-if="!busy&&!rows.length">
        当前范围没有匹配的记录。
      </p>
    </section>
  </main>
</template>

<style>
.engineering{max-width:1200px;margin:auto;padding:20px;line-height:1.6;overflow-wrap:anywhere}
.engineering header,.engineering nav,.engineering .fields{display:flex;align-items:center;gap:12px;flex-wrap:wrap}
.engineering h1{font-size:22px;flex:1;margin:0}
.engineering h2{font-size:17px;margin:0 0 10px}
.engineering nav{margin:16px 0}
.engineering section,.engineering form{border-top:1px solid #cbd5df;padding:16px 0;overflow:auto}
.engineering form{padding:16px;background:#f5f7f9}
.engineering label{display:inline-flex;gap:6px;align-items:center;margin:6px 12px 6px 0;flex-wrap:wrap}
.engineering input,.engineering textarea,.engineering select,.engineering button{font:inherit;padding:5px 9px;border:1px solid #98a9b7;background:white;color:inherit;max-width:100%}
.engineering button{cursor:pointer}.engineering button[aria-pressed=true],.engineering button[type=submit]{background:#213f54;color:white}
.engineering button:disabled{opacity:.6}.engineering table{width:100%;border-collapse:collapse;text-align:left}
.engineering td,.engineering th{padding:8px;border-bottom:1px solid #dce1e7;vertical-align:top}
.engineering [role=alert],.engineering .warning{color:#933a18}.engineering a{margin-right:10px;text-decoration:underline}
</style>
