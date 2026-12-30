<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from "vue";
import { useAuthStore } from "@/app/stores/auth";
import { read, type Models } from "../knowledge/work";
import EvidenceTable from "./EvidenceTable.vue";
import "./report.css";
const props=defineProps<{home?:boolean}>();
const auth=useAuthStore();
const board=ref<Models["ReportPanel"]>(),schedule=ref<Models["TurnaroundBoard"]>();
const project=ref(""),selected=ref(""),error=ref("");
const allowed=computed(()=>auth.can(props.home?"report:kpi:view":"report:dashboard:view"));
const sources=computed(()=>Object.values(board.value?.report?.sources??{}));
const projects=computed(()=>sources.value.filter(r=>r.kind==="PROJECT"&&r.detail?.startsWith("TURNAROUND/")));
const areas=computed(()=> {
  const groups=new Map<string,Models["TrialFact"][]>();
  for(const f of sources.value.filter(v=>["EQUIPMENT","WO","INTERLOCK","HAZARD_DUE","COMPLIANCE"].includes(v.kind??""))){
    const key=[f.unit??"未分装置",f.kind,f.state].join(" · ");
    groups.set(key,[...(groups.get(key)??[]),f]);
  }
  return groups;
});
const points=computed(()=>Object.values(schedule.value?.controls??{}).flat().filter(c=>c.kind==="H"&&c.result!=="PASS"));
let timer:number|undefined,epoch=0;
function stop(){window.clearTimeout(timer);epoch++;}
async function load(){
  stop();const request=epoch;
  if(!allowed.value){board.value=undefined;schedule.value=undefined;return;}
  error.value="";
  try{
    const data=await read<Models["ReportPanel"]>("/api/v1/report/"+(props.home?"home-cards":"dashboards/current/data"+(project.value?"?project="+encodeURIComponent(project.value):"")));
    const detail=data.project?await read<Models["TurnaroundBoard"]>("/api/v1/project/projects/"+data.project+"/turnaround"):undefined;
    if(request!==epoch||!allowed.value)return;
    board.value=data;schedule.value=detail;
    if(!props.home&&data.refreshSeconds)timer=window.setTimeout(load,data.refreshSeconds*1000);
  }catch{
    if(request!==epoch)return;
    board.value=undefined;schedule.value=undefined;error.value="未取得当前有权数据，请核对原件权限后刷新。";
  }
}
watch([project,()=>auth.user],()=>{board.value=undefined;schedule.value=undefined;selected.value="";void load();},{deep:true});
onMounted(load);onBeforeUnmount(stop);
</script>
<template>
  <div
    v-if="allowed"
    class="report-desk"
  >
    <header>
      <component :is="home?'h2':'h1'">
        {{ home?"设备概览":project?"大修调度":"管理看板" }}
      </component>
      <small>{{ board?.report?.cutoff }}</small>
      <select
        v-if="!home"
        v-model="project"
        aria-label="切换调度项目"
      >
        <option value="">
          常规看板
        </option><option
          v-for="p in projects"
          :key="p.id"
          :value="p.id"
        >
          {{ p.reference }} · {{ p.state }}
        </option>
      </select>
      <button @click="load">
        刷新
      </button>
      <router-link
        v-if="auth.can('report:kpi:view')"
        to="/report/manage"
      >
        报表与明细
      </router-link>
    </header>
    <p
      v-if="error"
      role="alert"
    >
      {{ error }}
    </p>
    <template v-if="board">
      <div class="facts">
        <button
          v-for="i in board.report?.indicators"
          :key="i.metric?.code"
          :class="{warn:i.missed}"
          @click="selected=selected===i.metric?.code?'':i.metric?.code??''"
        >
          {{ i.metric?.name }}<strong>{{ i.metric?.value??"待核" }} {{ i.metric?.unit }}</strong>
          <small>{{ i.missed?"未达标 · ":"" }}{{ i.metric?.note }}</small>
        </button>
      </div>
      <small>{{ board.notices?.join("　") }}</small>
      <div
        v-if="schedule"
        class="cols"
      >
        <section>
          <h2>大修进度 · {{ schedule.stage }}</h2>
          <p>实际 {{ schedule.network?.total?.actual??"待核" }}　计划 {{ schedule.network?.total?.planned??"待核" }}</p>
          <p>关键路径滞后项 {{ schedule.network?.delayed?.join("、")||"无可列明细" }}</p>
          <p
            v-for="warning in schedule.warnings"
            :key="warning"
            class="warn"
          >
            {{ warning }}
          </p>
          <router-link :to="'/project/projects/'+project">
            进入原项目调度与费用
          </router-link>
        </section>
        <section>
          <h2>未关闭 H 点与审查</h2>
          <p
            v-for="point in points"
            :key="point.id"
          >
            {{ point.title }} · {{ point.result }}
          </p>
          <p v-if="!points.length">
            未取得未关闭 H 点明细。
          </p>
          <p>安全问题 {{ schedule.summary?.safety??"待核" }}　质量问题 {{ schedule.summary?.quality??"待核" }}　开车前审查 {{ schedule.data?.pssr }}</p>
        </section>
      </div>
      <section v-else-if="!home">
        <h2>装置、工单与专业状态</h2>
        <details
          v-for="[label,rows] in areas"
          :key="label"
        >
          <summary>{{ label }} · {{ rows.length }}</summary>
          <p
            v-for="r in rows"
            :key="r.id"
          >
            {{ r.reference }} · {{ r.detail }} · {{ r.occurred }}
          </p>
        </details>
        <small v-if="!areas.size">未取得可见原件。</small>
      </section>
      <EvidenceTable
        v-if="selected&&board.report"
        :report="board.report"
        :selected="selected"
      />
    </template>
  </div>
</template>
