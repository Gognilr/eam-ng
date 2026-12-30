<script setup lang="ts">
import { computed, nextTick, onUnmounted, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { errorMessage } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";
import { get, label, post, stamp, type Model } from "./permit";
import PermitApplication from "./PermitApplication.vue";
import PermitPaper from "./PermitPaper.vue";
import "./permit.css";

const route=useRoute(), router=useRouter(), auth=useAuthStore();
const board=ref<Model["PermitDeskView"]>(), view=ref<Model["PermitView"]>();
const mode=ref(""), filter=ref(""), search=ref(""), notice=ref(""), reason=ref(""), busy=ref(false);
const tab=ref("记录"), stale=ref(false), source=ref<Model["PermitFile"]>();
const file=computed(()=>view.value?.file), order=computed(()=>String(route.query.order ?? ""));
const root=computed(()=>route.name==="maint.permit.list"?"/maint/permits":"/permits");
const details=computed(()=>board.value?.rows?.filter(v=>(!order.value||v.order===order.value)
  && (!filter.value||v.status===filter.value) && [v.number,v.task,v.order].join(" ").includes(search.value.trim())));
const stop=computed(()=>view.value?.availableActions?.some(v=>v.action==="stop"));
let epoch=0, timer:number|undefined;
let queued: Model["PermitInput"] | undefined;
async function read(id?:string, polling=false) {
  const token=++epoch;
  if (!polling) {
    view.value=undefined;board.value=undefined;mode.value="";reason.value="";queued=undefined;
    stale.value=false;notice.value="";
  }
  try {
    const boardData = !id ? await get<Model["PermitDeskView"]>("permits") : undefined;
    const item = id ? await get<Model["PermitView"]>("permits/"+encodeURIComponent(id)) : undefined;
    if (token!==epoch) return;
    board.value=boardData;view.value=item;stale.value=false;notice.value="";
  } catch(e){
    if(token===epoch){stale.value=true;notice.value=errorMessage(e);view.value=undefined;board.value=undefined;}
  }
}
watch(()=>route.fullPath,()=>{
  tab.value="记录";
  void read(String(route.params.id ?? ""));
},{immediate:true});
watch(tab, value=>{
  window.clearInterval(timer);
  if(value==="现场公示")timer=window.setInterval(()=>{
    if(!busy.value&&route.params.id)void read(String(route.params.id),true);
  },15000);
});
onUnmounted(()=>{++epoch;window.clearInterval(timer);});
function select(id:string){void router.push({path:root.value+"/"+id,query:route.query});}
function create(type:string, original?:Model["PermitFile"]){source.value=original;mode.value=type;}
async function halt(){
  const f=file.value;
  if (!f?.id||busy.value||!stop.value) return;
  const token=++epoch;
  busy.value=true;
  if (!queued||queued.note!==(reason.value||"发现险情，现场已叫停"))queued={operation:crypto.randomUUID(),version:f.version,
    observed:new Date().toISOString(),note:reason.value||"发现险情，现场已叫停",target:"",clauses:[]};
  try{
    const data=await post<Model["PermitView"]>("permits/"+f.id+"/actions/stop",{input:queued});
    if(token===epoch){view.value=data;queued=undefined;notice.value="已回读叫停回执，请确认现场撤离。";}
  }catch(e){if(token===epoch)notice.value="尚未取得回执，先现场叫停撤离。"+errorMessage(e);}
  finally{busy.value=false;}
}
async function printPaper(){
  if(!file.value?.id)return;
  const id=file.value.id;
  await read(id,true);
  await nextTick();
  if(view.value?.file?.id===id&&!stale.value&&tab.value==="票面")window.print();
}
</script>
<template>
  <main class="permit-desk">
    <header>
      <h1>{{ file?.number ?? "作业许可与历史" }}</h1>
      <button
        v-if="mode"
        @click="mode=''"
      >
        取消编制
      </button>
      <RouterLink
        v-if="file"
        :to="{path:root,query:route.query}"
      >
        返回清单
      </RouterLink>
      <RouterLink
        v-if="router.hasRoute('specialty.energy.list')"
        :to="{path:'/specialty/energy',query:{order:file?.plan?.order??order}}"
      >
        专业联系单
      </RouterLink>
      <RouterLink
        v-if="router.hasRoute('contractor.gate.list')"
        to="/contractor/gate"
      >
        出入核验
      </RouterLink>
      <RouterLink
        v-if="router.hasRoute('contractor.presence.list')"
        to="/contractor/presence"
      >
        人员在场
      </RouterLink>
      <RouterLink
        v-if="router.hasRoute('contractor.training.list')"
        to="/contractor/training"
      >
        培训考试
      </RouterLink>
      <RouterLink
        v-if="router.hasRoute('hazard.hazard.list')"
        to="/hazard/hazards"
      >
        隐患整改
      </RouterLink>
      <button
        v-if="!mode"
        :disabled="busy"
        @click="read(String(route.params.id??''))"
      >
        刷新
      </button>
    </header>
    <p
      v-if="notice"
      role="alert"
      class="warn"
    >
      {{ notice }}
    </p>
    <p
      v-if="stale"
      class="warn"
    >
      未取得实时状态，请现场暂停核实。
    </p>
    <PermitApplication
      v-if="mode"
      :mode="mode"
      :order="order"
      :source="source"
      @saved="select"
    />
    <template v-else-if="board">
      <p
        v-if="!board.enabled"
        class="warn"
      >
        许可模块已停用。历史可查，外部原票须逐票核实，原票号不能单独放行。
      </p>
      <nav>
        <input
          v-model="search"
          placeholder="票号、任务或工单"
        >
        <select v-model="filter">
          <option value="">
            全部状态
          </option>
          <option
            v-for="state in new Set(board.rows?.map(x=>x.status))"
            :key="state"
            :value="state"
          >
            {{ label(state) }}
          </option>
        </select>
        <button @click="filter='ACTIVE'">
          当班作业
        </button>
        <button
          v-for="code in board.availableActions"
          :key="code"
          class="primary"
          @click="create(code)"
        >
          {{ label(code) }}
        </button>
      </nav>
      <p class="muted">
        工单 {{ order||"全部" }}　数据时间 {{ stamp(board.asOf) }}　共 {{ details?.length }} 项
      </p>
      <div class="scroll">
        <table class="data">
          <thead><tr><th>票号与来源</th><th>任务</th><th>分项</th><th>档次</th><th>实际状态</th><th>截止</th></tr></thead>
          <tbody>
            <tr
              v-for="row in details"
              :key="row.id"
            >
              <td>
                <button @click="row.id && select(row.id)">
                  {{ row.number }}
                </button> {{ label(row.mode) }}
              </td>
              <td>{{ row.task }}</td><td>{{ row.types?.map(label).join("、") }}</td><td>{{ label(row.tier) }}</td>
              <td>{{ row.frozen?"待对账":label(row.status) }}</td><td>{{ stamp(row.deadline) }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </template>
    <template v-else-if="file && view">
      <nav>
        <button
          v-for="name in ['记录','隔离与检测','现场公示','票面']"
          :key="name"
          :class="{primary:tab===name}"
          @click="tab=name"
        >
          {{ name }}
        </button>
        <button
          v-if="tab==='票面'"
          @click="printPaper"
        >
          打印三联 / 保存 PDF
        </button>
        <button
          v-if="auth.can('permit:permit:apply') && ['RETURNED','CANCELLED','EXPIRED','CLOSED'].includes(file.status??'') && file.plan?.mode==='INTERNAL'"
          @click="create('INTERNAL',file)"
        >
          复制为新申请
        </button>
      </nav>
      <p
        v-for="warning in view.warnings"
        :key="warning"
        class="warn"
      >
        {{ warning }}
      </p>
      <section class="sheet">
        <img
          v-if="tab==='现场公示'"
          :src="'data:image/png;base64,'+view.qr"
          width="130"
          alt="实时公示码"
          style="float:right"
        >
        <h2>{{ file.plan?.task }}　{{ label(file.tier) }} · {{ label(file.status) }}</h2>
        <p>{{ file.equipmentName }} · {{ file.locationName }}　{{ file.plan?.scope }}　截止 {{ stamp(file.deadline) }}</p>
        <p>第 {{ file.shift }} 班　当班截止 {{ stamp(file.shiftEnd) }}　开工 {{ stamp(file.started) }}　监护 {{ stamp(file.guarded) }}</p>
        <p>当班交底 {{ file.history?.filter(v=>v.shift===file?.shift&&v.action==='brief').length }} 人　最近检测 {{ stamp(file.readings?.at(-1)?.sample?.taken) }} {{ file.readings?.length ? (file.readings.at(-1)?.valid?"合格":"无效"):"无记录" }}</p>
        <p class="muted">
          数据时间 {{ stamp(view.asOf) }}　版本 {{ file.version }}　规则 {{ file.policyVersion }}　须以核准原件为准
        </p>
        <div
          v-if="stop"
          class="line"
        >
          <input
            v-model.trim="reason"
            placeholder="险情或叫停原因"
          ><button
            class="stop"
            :disabled="busy"
            @click="halt"
          >
            立即叫停并撤离
          </button>
        </div>
      </section>
      <PermitPaper
        v-if="tab==='票面'"
        :view="view"
      />
      <template v-if="tab==='记录'">
        <section class="sheet">
          <h2>作业申请</h2><p>工单 {{ file.plan?.order }}　原票依据 {{ file.plan?.external }}　应急 {{ file.plan?.emergency }}</p>
          <p
            v-for="(part,i) in file.parts"
            :key="part.type"
          >
            {{ file.number }}/{{ i+1 }}　{{ label(part.type) }} {{ label(part.grade) }} · {{ stamp(part.until) }}　{{ part.measures?.join("、") }}
          </p>
          <p
            v-for="v in file.plan?.jha"
            :key="v.step"
          >
            {{ v.step }}　{{ v.hazard }}　{{ v.consequence }}　{{ v.control }}
          </p>
          <p>签批顺序　{{ file.approvals?.map(label).join(" → ") }}</p>
          <p
            v-for="member in file.roster"
            :key="String(member.person)+member.role"
          >
            {{ label(member.role) }}　{{ member.person }}
          </p>
        </section>
        <div class="scroll">
          <table class="data">
            <thead><tr><th>班次与时间</th><th>办理</th><th>结果及说明</th><th>签名原件</th></tr></thead>
            <tbody>
              <tr
                v-for="e in file.history"
                :key="e.operation"
              >
                <td>{{ e.shift }}　{{ stamp(e.at) }}</td><td>{{ label(e.action) }} {{ e.input?.target }}</td>
                <td>
                  {{ label(e.result) }}　{{ e.input?.note }}
                  <RouterLink
                    v-if="e.action==='patrol' && e.result!=='PASS' && e.operation && router.hasRoute('hazard.hazard.report')"
                    :to="{name:'hazard.hazard.report',query:{permit:file.id,patrol:e.operation}}"
                  >
                    转隐患初报
                  </RouterLink>
                </td><td>{{ e.signature ?? "事件记录" }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </template>
      <section
        v-if="tab==='隔离与检测'"
        class="sheet"
      >
        <h2>隔离清单 · 锁箱 {{ file.plan?.box }}</h2>
        <p
          v-for="v in file.plan?.points"
          :key="v.point"
        >
          {{ v.point }}　{{ v.method }}　{{ v.verify }}　
          <span
            v-for="e in file.history?.filter(e=>e.input?.target===v.point)"
            :key="e.operation"
          >{{ label(e.action) }} {{ label(e.result) }} {{ e.input?.lockNo }} {{ e.input?.tagNo }}　</span>
        </p>
        <p
          v-for="link in view.links"
          :key="link.id"
        >
          <RouterLink :to="'/specialty/energy/'+link.id">
            {{ link.number }}
          </RouterLink>　{{ label(link.state) }}
        </p>
        <h2>原始检测记录</h2>
        <div
          v-for="(g,n) in file.plan?.gases"
          :key="n"
        >
          <h3>{{ label(g.type) }} · {{ g.medium }} / {{ g.point }} / {{ g.item }}　{{ g.low }} ～ {{ g.high }} {{ g.unit }}</h3>
          <p
            v-for="r in file.readings?.filter(r=>r.sample?.index===n)"
            :key="r.received"
          >
            {{ stamp(r.sample?.taken) }}　{{ r.sample?.reading }} {{ r.sample?.unit }}　{{ r.valid?"合格":"无效" }}　仪器 {{ r.sample?.meter }}　检定版本 {{ r.certificate }}
          </p>
        </div>
      </section>
    </template>
  </main>
</template>
