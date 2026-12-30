<script setup lang="ts">
import { onMounted, onBeforeUnmount, ref, reactive, computed, watch } from "vue";
import { useRoute } from "vue-router";
import { contractorResponse } from "@/api/client";
import { ctr, read, write, useWork, type Models } from "../knowledge/work";
import GateApplication from "./GateApplication.vue";
import GateLocation from "./GateLocation.vue";
import GuardStation from "./GuardStation.vue";

const route = useRoute();
const { auth, busy, run, message, error, current, lost } = useWork();
const tab = computed(() => String(route.meta.menuPath).split("/").pop() ?? "");
const titles: Record<string,string> = { entries:"入厂许可", passes:"准入证", materials:"物资进出与外修", gate:"出入核验",
  presence:"在场与应急清点", access:"门禁授权与对账", cameras:"视频联动" };
const labels: Record<string,string> = { DRAFT:"待提交", ACTIVE:"已生效", LEADER:"待加签", LEADER_REVIEW:"加签中",
  TRAINING:"培训中", SECURITY:"待送综治审批", SECURITY_REVIEW:"综治审批中", ISSUING:"待制证", VALID:"有效",
  REVOKED:"已撤销", SUSPENDED:"暂停", RESTRICTED:"准入受限", EXPIRED:"已过期", FUTURE:"尚未生效",
  APPROVAL:"初审", APPROVED:"已批准", EXTEND:"延期", REJECTED:"驳回", RETURNED:"退回", WITHDRAWN:"撤回",
  CANCELLED:"已取消", REVIEWING:"审批中", REGISTERED:"已登记", IN_PLANT:"在厂", OUT:"出厂", IN:"进厂", RETURN:"返厂",
  CLOSED:"已关闭", ANOMALY:"异常", submit:"提交审批", security:"送综治审批", leader:"提交领导加签", recheck:"刷新培训",
  extend:"申请延期", close:"办理清退", issue:"签发准入证", cancel:"取消", revoke:"撤销", suspend:"暂停",
  PENDING:"待下发", PUSHED:"已下发", MANUAL:"待人工处理", EXPORT_PENDING:"待交换", RETAINED:"另证仍有效" };
const label = (s?: string) => s ? labels[s] ?? s : "待办";
const entries = ref<Models["EntryCard"][]>([]);
const passes = ref<Models["Badge"][]>([]);
const goods = ref<Models["MaterialCard"][]>([]);
const presence = ref<Models["Muster"]>();
const report = ref<Models["AccessReport"]>();
const cameras = ref<Models["GateMap"][]>([]);
const area = ref<Models["LocationRef"]>();
const day = ref(new Intl.DateTimeFormat("sv-SE",{timeZone:"Asia/Shanghai"}).format(new Date()));
const filter = computed(() => "?day=" + day.value + (area.value?.id ? "&location=" + area.value.id : ""));
const reason = ref("");
const until = ref("");
const editor = ref("");
const parent = ref<Models["EntryCard"]>();
const link = ref<Models["EntryCard"]>();
const mapping = reactive({ code:"", keyArea:false, enabled:true, version: undefined as number | undefined });
const events = ref("");
const focus = ref("");
const image = ref("");
const movie = ref("");
const playbackAt = ref("");
const retry = new Map<string,string>();
function clearImage() { if (image.value) URL.revokeObjectURL(image.value); image.value = ""; }
onBeforeUnmount(clearImage);
async function load() {
  clearImage();
  movie.value = "";
  const key = tab.value;
  const id = route.params.id ? "?id="+encodeURIComponent(String(route.params.id)) : "";
  if (key==="entries") entries.value = await read(ctr+"entries"+id);
  if (key==="passes") passes.value = await read(ctr+"passes");
  if (key==="materials") goods.value = await read(ctr+"materials"+id);
  if (key==="presence") presence.value = await read(ctr+"presence"+filter.value);
  if (key==="access") report.value = await read(ctr+"access-groups");
  if (key==="cameras") cameras.value = await read(ctr+"cameras");
}
function reload() { void run(load); }
onMounted(reload);
watch(() => route.fullPath, () => { editor.value=""; area.value=undefined; reload(); });
function edit(kind:string,p?: Models["EntryCard"],l?: Models["EntryCard"]) {
  editor.value=kind; parent.value=p; link.value=l;
}
function action(row: Models["EntryCard"] | Models["Badge"] | Models["MaterialCard"], act:string) {
  void run(async () => {
    const key=[row.id,act,row.version,reason.value,until.value].join("|");
    const operationId=retry.get(key) ?? crypto.randomUUID();
    retry.set(key,operationId);
    await write(ctr+tab.value+"/"+row.id+"/actions/"+act, { operationId, version:row.version,
      reason: reason.value || undefined, until: act==="extend" ? until.value : undefined });
    await load();
    retry.delete(key); reason.value=""; until.value="";
  },"已保存，状态已重新读取。");
}
function file(path:string, name?:string) {
  void run(async () => {
    const response=await contractorResponse(ctr+path,{method:name?"POST":"GET"});
    const blob=await response.blob();
    if (!current()) return;
    clearImage();
    image.value=URL.createObjectURL(blob);
    if (name) {
      const anchor=document.createElement("a");
      anchor.href=image.value; anchor.download=name; anchor.click();
      clearImage();
    }
  });
}
function video(locationId?:string) {
  void run(async () => {
    movie.value="";
    const at=playbackAt.value ? "&at="+encodeURIComponent(new Date(playbackAt.value+":00+08:00").toISOString()) : "";
    const result=await read<Models["VideoLink"]>(ctr+"video/live?locationId="+locationId+at);
    if(result.enabled && result.url && current())movie.value=result.url;
    else throw new Error("视频未开启或尚无授权通道");
  });
}
function configure() {
  void run(async () => {
    const url=tab.value==="access"?"access-groups":"cameras";
    await contractorResponse(ctr+url,{method:"POST",headers:{"Content-Type":"application/json"},
      body:JSON.stringify({...mapping,locationId:area.value?.id})});
    area.value=undefined;
    mapping.version=undefined;
    await load();
  },"已更新映射。");
}
function importEvents() {
  void run(async () => {
    const rows=events.value.trim().split(/\r?\n/).map(line=>{
      const [eventKey,passId,locationId,point,direction,at]=line.split("\t");
      return {eventKey,passId,locationId,point,direction,at};
    });
    await contractorResponse(ctr+"access-events",{method:"POST",headers:{"Content-Type":"application/json"},body:JSON.stringify({events:rows})});
    events.value=""; await load();
  },"已导入。重复事件保留原回执。");
}
function printList(){ window.print(); }
</script>
<template>
  <main class="gate">
    <header>
      <h1>{{ titles[tab] }}</h1><button
        v-if="tab!=='gate'"
        :disabled="busy"
        @click="reload"
      >
        刷新
      </button>
    </header>
    <p
      v-if="error"
      role="alert"
    >
      {{ error }}
    </p><p
      v-if="message"
      role="status"
    >
      {{ message }}
    </p>
    <template v-if="current() && !lost">
      <GuardStation v-if="tab==='gate'" />
      <GateApplication
        v-else-if="editor"
        :entry="editor==='entry'"
        :parent="parent"
        :link="link"
        @saved="id=>{focus=id;editor='';reload()}"
        @cancel="editor=''"
      />
      <fieldset
        v-else
        :disabled="busy"
      >
        <div class="actions">
          <button
            v-if="tab==='entries' && auth.can('contractor:entry:apply')"
            @click="edit('entry')"
          >
            新建申请
          </button>
          <button
            v-if="tab==='materials' && auth.can('contractor:material:apply')"
            @click="edit('material')"
          >
            登记物资
          </button>
          <label v-if="['entries','passes'].includes(tab)">办理原因<input v-model.trim="reason"></label>
          <label v-if="tab==='entries'">延期至<input
            v-model="until"
            type="date"
          ></label>
        </div>
        <img
          v-if="image"
          :src="image"
          alt="受控核验原件"
          width="260"
        >
        <button
          v-if="image"
          @click="clearImage"
        >
          收起
        </button>
        <template v-if="tab==='entries'">
          <article
            v-for="row in entries"
            :key="row.id"
            :class="{selected:focus===row.id}"
          >
            <h2>{{ row.number }} · {{ row.company }} · {{ label(row.status) }}</h2>
            <p>{{ row.input?.purpose }} · {{ row.input?.validFrom }} 至 {{ row.validTo }} · 陪同 {{ row.escort || "无" }}</p>
            <p>目的地 {{ row.zones?.map(z=>z.name).join("、") }} <b v-if="row.leaderRequired">需领导加签</b></p>
            <p
              v-for="p in row.people"
              :key="p.id"
            >
              {{ p.name }} · {{ p.qualified?"资格已核":"资格不符" }} · {{ p.trained?"培训达标":"培训待核" }}
            </p>
            <p
              v-if="row.input?.items?.length"
              role="alert"
            >
              随行物品成单待确认，不可放行。{{ row.input.items.map(i=>i.name).join("、") }}
            </p>
            <p
              v-for="r in row.reviews"
              :key="r.instanceId"
            >
              {{ label(r.stage) }} · {{ label(r.result) }} · {{ r.instanceId }}
            </p>
            <button
              v-for="act in row.availableActions?.filter(a=>a!=='register-goods' && a!=='add-persons')"
              :key="act"
              @click="action(row,act)"
            >
              {{ label(act) }}
            </button>
            <button
              v-if="row.availableActions?.includes('add-persons')"
              @click="edit('entry',row)"
            >
              补充人员
            </button>
            <button
              v-if="row.availableActions?.includes('register-goods')"
              @click="edit('material',undefined,row)"
            >
              关联普通外来物资
            </button>
          </article>
        </template>
        <template v-if="tab==='passes'">
          <article
            v-for="p in passes"
            :key="p.id"
          >
            <img
              v-if="p.photo"
              width="84"
              alt="本人核对"
              :src="'data:image/jpeg;base64,'+p.photo"
            >
            <h2>{{ p.name }} · {{ p.company }} · {{ label(p.status) }}</h2>
            <p>{{ p.number }} · {{ p.validFrom }} 至 {{ p.validTo }} · {{ p.zones?.map(z=>z.name).join("、") }} · 陪同 {{ p.escort || "无" }}</p>
            <button @click="file('passes/'+p.id+'/qr')">
              显示电子证码
            </button>
            <button
              v-for="act in p.availableActions"
              :key="act"
              @click="action(p,act)"
            >
              {{ label(act) }}
            </button>
          </article>
        </template>
        <template v-if="tab==='materials'">
          <article
            v-for="item in goods"
            :key="item.id"
            :class="{selected:focus===item.id}"
          >
            <h2>{{ item.number }} · {{ item.company }} · {{ label(item.status) }}</h2>
            <p>{{ item.reason }} {{ item.workOrder }} {{ item.accessories }} <span v-if="item.expectedBack">预计 {{ item.expectedBack }} 返厂</span> <strong v-if="item.overdue">逾期未返</strong></p>
            <table>
              <thead><tr><th>物品与实物号</th><th>登记</th><th>实收</th><th>出厂</th><th>余量</th><th>返厂</th></tr></thead>
              <tbody>
                <tr
                  v-for="l in item.lines"
                  :key="l.id"
                >
                  <td>{{ l.name }} {{ l.serial }} · {{ l.unit }}</td><td>{{ l.planned }}</td><td>{{ l.received }}</td><td>{{ l.outbound }}</td><td>{{ l.remaining }}</td><td>{{ l.returned }}</td>
                </tr>
              </tbody>
            </table>
            <p
              v-for="r in item.reviews"
              :key="r.instanceId"
            >
              审批 {{ label(r.result) }} · {{ r.instanceId }}
            </p>
            <p
              v-for="move of item.moves"
              :key="move.id"
            >
              {{ move.at }} · {{ label(move.direction) }} · {{ move.anomaly }}
              <span
                v-for="l of move.lines"
                :key="l.lineId"
              > {{ item.lines?.find(i=>i.id===l.lineId)?.name }} × {{ l.quantity }}</span>
              <button
                v-if="move.photo"
                @click="file('materials/'+item.id+'/moves/'+move.id+'/photo')"
              >
                异常照片
              </button>
            </p>
            <button @click="file('materials/'+item.id+'/qr')">
              显示核验码
            </button>
            <button
              v-for="act in item.availableActions"
              :key="act"
              @click="action(item,act)"
            >
              {{ label(act) }}
            </button>
          </article>
        </template>
        <label v-if="['presence','cameras'].includes(tab) && auth.can('contractor:video:view')">回放时间（留空看实时）<input
          v-model="playbackAt"
          type="datetime-local"
        ></label>
        <template v-if="tab==='presence'">
          <div class="filters">
            <label>统计日<input
              v-model="day"
              type="date"
              @change="reload"
            ></label>
            <GateLocation @pick="n=>{area=n;reload()}" /><button @click="area=undefined;reload()">
              全部可见区域
            </button>
            <button @click="file('presence/muster'+filter,'应急清点.xlsx')">
              导出 Excel
            </button>
            <button @click="printList">
              打印清点表或存为 PDF
            </button>
          </div>
          <h2>{{ area?.name || "全部可见区域" }} · 当前在场 {{ presence?.people?.length }} 人</h2>
          <table>
            <thead><tr><th>区域</th><th>姓名</th><th>单位</th><th>许可</th><th>入场时间</th><th>现场核对</th></tr></thead>
            <tbody>
              <tr
                v-for="p in presence?.people"
                :key="p.personId"
              >
                <td>{{ p.area }}</td><td>{{ p.name }}</td><td>{{ p.company }}</td><td>{{ p.number }}</td><td>{{ p.enteredAt }}</td>
                <td>
                  <strong v-if="p.expired">失效仍在场</strong><button
                    v-if="auth.can('contractor:video:view')"
                    @click="video(p.locationId)"
                  >
                    区域视频
                  </button>
                </td>
              </tr>
            </tbody>
          </table>
          <div class="history">
            <h2>当日入场 {{ presence?.visits }} 人次，去重 {{ presence?.distinctPeople }} 人</h2>
            <p
              v-for="(r,i) of presence?.history"
              :key="i"
            >
              {{ r.occurredAt }} · {{ r.name }} · {{ r.area }} · {{ label(r.direction) }} · {{ r.source }} · 接收 {{ r.receivedAt }}
            </p>
          </div>
        </template>
        <template v-if="tab==='access' || tab==='cameras'">
          <GateLocation @pick="n=>{area=n;mapping.version=undefined}" />
          <form @submit.prevent="configure">
            {{ area?.name }} <label>{{ tab==="access"?"权限组":"通道" }}<input
              v-model.trim="mapping.code"
              required
            ></label>
            <label v-if="tab==='access'"><input
              v-model="mapping.keyArea"
              type="checkbox"
            >重点区域</label>
            <label><input
              v-model="mapping.enabled"
              type="checkbox"
            >启用</label>
            <button :disabled="!area?.id">
              保存映射
            </button>
          </form>
          <p
            v-for="row of tab==='access'?report?.mappings:cameras"
            :key="row.locationId"
          >
            {{ row.name }} · {{ row.code }} · {{ row.enabled?"启用":"停用" }}
            <button @click="area={id:row.locationId,name:row.name};Object.assign(mapping,row)">
              编辑
            </button>
            <button
              v-if="tab==='cameras' && auth.can('contractor:video:view')"
              @click="video(row.locationId)"
            >
              查看视频
            </button>
          </p>
          <template v-if="tab==='access' && report">
            <h2>{{ report.mode }} · {{ report.status }} · {{ report.manual?"扫码登记":"对接通行" }}</h2>
            <button
              v-if="report.mode!=='ICC_API'"
              @click="file('access/export','门禁交换.zip')"
            >
              导出授权及撤销名单
            </button>
            <div v-if="report.mode==='FILE'">
              <label>粘贴通行记录，每行依次为事件号、证号、位置号、门点、方向、带时区时间，用制表符分隔<textarea v-model="events" /></label>
              <button @click="importEvents">
                导入通行记录
              </button>
            </div>
            <p
              v-for="d in report.differences"
              :key="String(d.personId)+d.groupCode"
              role="alert"
            >
              {{ d.personId }} · {{ d.groupCode }} · 应有 {{ d.expected || "无" }} · 实有 {{ d.actual || "无" }}
            </p>
            <p
              v-for="g of report.grants"
              :key="String(g.passId)+g.groupCode"
            >
              {{ g.passId }} · {{ g.groupCode }} · {{ g.desired?"授权至 "+g.until:"应撤销" }} · {{ label(g.state) }} {{ g.receiptAt }}
            </p>
          </template>
        </template>
        <video
          v-if="movie"
          controls
          :src="movie"
        />
      </fieldset>
    </template>
  </main>
</template>
<style scoped>
.gate { padding: 20px; max-width: 1180px; margin: auto; }
header, .actions { display:flex; gap:12px; align-items:center; flex-wrap:wrap; }
h1 { font-size:22px; } h2, .gate :deep(h2) { font-size:17px; margin:12px 0; }
.gate :deep(fieldset) { border:0; padding:8px 0; min-width:0; }
.gate :deep(label) { display:inline-flex; align-items:center; gap:6px; margin:6px 16px 6px 0; }
.gate :deep(input),.gate :deep(select),.gate :deep(button),.gate :deep(textarea) { min-height:34px; padding:5px 9px; border:1px solid #a3adb5; border-radius:3px; font:inherit; }
.gate :deep(button) { background:white; margin:4px 8px 4px 0; cursor:pointer; }
.gate :deep(button:hover) { border-color:currentColor; }
article { border-top:1px solid #cdd3d9; padding:12px 0; }
.selected { border-left:3px solid currentColor; padding-left:12px; }
table { border-collapse:collapse; width:100%; }
th,td { padding:10px; border-bottom:1px solid #ccd3dc; text-align:left; }
.gate :deep([role=alert]),.gate :deep(strong) { color:#a03822; }
@media print {
  .filters,.history,button,video { display:none; }
  tr { break-inside:avoid; } .gate { padding:0; }
}
</style>
