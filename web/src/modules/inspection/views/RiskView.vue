<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { inspection, type InspectionSchema as S } from "@/api/inspection";
import { rawRequest, uploadFile } from "@/api/client";
import { errorMessage } from "@/api/problem";
import { formatDateTime } from "@/utils/date-time";
import { fieldWrite, readField } from "../field";
import { useInspectionRead } from "../requests";
import PlanEditor from "../components/PlanEditor.vue";
import ReferencePicker from "../components/ReferencePicker.vue";
import type { Choice } from "../references";
import PhotoEvidence from "../components/PhotoEvidence.vue";

const board=useInspectionRead(()=>"hazard/risk/objects",readField<S["RiskBoard"]>);
const can=(name:string)=>board.data.value?.availableActions?.includes(name);
const write=fieldWrite();
const model=ref<S["RiskAssessment"]>({target:{},measure:{},factors:[],methodVersion:0});
const method=computed(()=>board.data.value?.methods?.find(m=>m.code===model.value.method));
const owners=ref<Partial<Record<"mainOwner"|"technicalOwner"|"operator",Choice>>>({});
const roles={mainOwner:"主要负责人",technicalOwner:"技术负责人",operator:"操作负责人"};
const org=ref<Choice>();
const location=ref<Choice>();
const machine=ref<Choice>();
const selected=ref<S["RiskLine"]>();
const query=ref("");
const planId=ref("");
const original=ref<S["PlanDefinition"]>();
function choosePlan(value:S["PlanDefinition"]){
  original.value=value;
  checkId.value="";
}
watch(planId,()=>{original.value=undefined;checkId.value=""});
const checkId=ref("");
const plans=useInspectionRead(()=>selected.value?{page:1,size:100,q:query.value||undefined,enabled:true}:undefined,inspection.plans,false);
const source=computed(()=>plans.data.value?.items?.find(p=>p.id===planId.value));
const activeEquipment=computed(()=>selected.value?.detail?.target.equipment ?? machine.value?.id);
const items=useInspectionRead(()=>activeEquipment.value && original.value?.layer ? {equipment:activeEquipment.value,layer:original.value.layer}:undefined,
  (q,signal)=>inspection.applicable(q.equipment,q.layer,signal),false);
const record=ref("");
const checks=useInspectionRead(()=>record.value?"hazard/risk/check-records?measureId="+record.value:undefined,readField<S["InspectionReading"][]>,false);
const message=ref("");
const grade=["LOW","MEDIUM","HIGH","MAJOR"];
const names=["低","一般","较大","重大"];
const colors=["#2269ae","#e5c234","#df7623","#bc3030"];
const config=ref<S["RiskMethod"]>();
const choices=ref("");
const thresholds=ref("");
const matrix=ref("");
function configure(m:S["RiskMethod"]){
  config.value={...m};
  choices.value=m.factors?.map((v,i)=>v+"="+m.choices?.[i]?.join(",")).join("\n")??"";
  thresholds.value=m.limits?.join(",")??"";
  matrix.value=m.matrix?.map(r=>r.join(",")).join("\n")??"";
}
function saveMethod(){
  const rows=choices.value.split("\n").map(line=>line.split("="));
  const numbers=(line:string)=>line.split(",").map(Number);
  void write.send("hazard/risk/methods",{...config.value,factors:rows.map(r=>r[0]),choices:rows.map(r=>numbers(r[1]??"")),
    limits:numbers(thresholds.value),matrix:matrix.value?matrix.value.split("\n").map(numbers):undefined},saved);
}
function saved(){
  selected.value=config.value=undefined;
  write.reset();
  message.value="已保存，正在重新读取管控清单。";
  board.refresh();
}
function assess(){
  if (!method.value) return;
  const target={...model.value.target,owner:org.value?.id,location:location.value?.id,equipment:machine.value?.id,
    mainOwner:owners.value.mainOwner?.id,technicalOwner:owners.value.technicalOwner?.id,operator:owners.value.operator?.id};
  void write.send("hazard/risk/objects",{...model.value,target,methodVersion:method.value.version},saved);
}
function sync(){
  const item=items.data.value?.items?.find(i=>i.id===checkId.value);
  if(!item||!selected.value?.id||!original.value)return;
  void write.send("hazard/risk/measures/"+selected.value.id+"/actions/sync-check-plan",{
    version:selected.value.version,equipment:activeEquipment.value,checkItem:item.id,content:item.item?.name,
    definition:original.value},saved);
}
const image=ref("");
const area=ref<Choice>();
const areas=ref<S["RiskArea"][]>([]);
const vertices=ref<number[][]>([]);
const photo=useInspectionRead(()=>image.value||undefined,inspection.photo,false);
const url=ref("");
watch(photo.data,(blob,_,cleanup)=>{
  url.value="";
  if(blob && blob.type.startsWith("image/")){
    const value=URL.createObjectURL(blob);
    url.value=value;
    cleanup(()=>URL.revokeObjectURL(value));
  }
});
watch(board.data,value=>{image.value=value?.map?.image??""; areas.value=value?.map?.areas??[];vertices.value=[];});
function region(id?:string){
  return Math.max(-1,...(board.data.value?.measures??[]).filter(r=>r.detail?.target.location===id).map(r=>grade.indexOf(r.highest??"")));
}
function mark(e:MouseEvent){
  if(!can("map")||!area.value)return;
  const box=(e.currentTarget as Element).getBoundingClientRect();
  vertices.value.push([(e.clientX-box.left)/box.width,(e.clientY-box.top)/box.height]);
}
async function loadMap(e:Event){
  const file=(e.target as HTMLInputElement).files?.[0];
  if(!file)return;
  try{image.value=(await uploadFile(file,"PHOTO")).id??"";areas.value=[];vertices.value=[];}
  catch(error){message.value=errorMessage(error);}
}
function saveMap(){
  const body={image:image.value,name:"风险分区",areas:areas.value,version:board.data.value?.map?.version};
  void write.submit(body,(key,signal)=>rawRequest("/api/v1/hazard/risk/map",{method:"PUT",signal,headers:{
    "Content-Type":"application/json","Idempotency-Key":key},body:JSON.stringify(body)}),saved);
}
</script>
<template>
  <main class="inspection-stack">
    <h1>风险分级与排查</h1>
    <p role="status">
      {{ message }}
    </p>
    <p role="alert">
      {{ board.failure.value || write.failure.value || checks.failure.value || items.failure.value || plans.failure.value || photo.failure.value }}
    </p>
    <button @click="write.reset(); board.refresh()">
      按当前权限重读
    </button>
    <fieldset
      class="inspection-stack"
      :disabled="write.busy.value || write.conflict.value"
    >
      <details v-if="can('method')">
        <summary>评价方法及分级边界</summary>
        <button
          v-for="m in board.data.value?.methods"
          :key="m.code"
          @click="configure(m)"
        >
          {{ m.name }} · 版本 {{ m.version }}
        </button>
        <button @click="configure({enabled:true})">
          新增方法
        </button>
        <form
          v-if="config"
          class="inspection-stack"
          @submit.prevent="saveMethod"
        >
          <label>编码<input
            v-model.trim="config.code"
            required
            :readonly="config.version!=null"
          ></label>
          <label>名称<input
            v-model.trim="config.name"
            required
          ></label>
          <label>每行一个因子，例如 可能性=1,2,3<textarea
            v-model.trim="choices"
            required
          /></label>
          <label>四级区间的三个上界，从小到大，逗号分隔<input
            v-model.trim="thresholds"
            required
          ></label>
          <label>查表分值，每行用逗号分隔，乘积法留空<textarea v-model.trim="matrix" /></label>
          <label><input
            v-model="config.enabled"
            type="checkbox"
          >启用</label><button>保存方法</button>
        </form>
      </details>
      <details v-if="can('assess')">
        <summary>登记风险事件和管控措施</summary>
        <form
          class="inspection-stack"
          @submit.prevent="assess"
        >
          <div class="inspection-line">
            <label>对象编码<input
              v-model.trim="model.target.code"
              required
            ></label>
            <label>对象名称<input
              v-model.trim="model.target.name"
              required
            ></label>
            <label>作业类型编码（活动类）<input v-model.trim="model.target.workType"></label>
          </div>
          <ReferencePicker
            kind="org"
            caption="属地"
            :selected="org"
            @select="org=$event"
          />
          <ReferencePicker
            kind="location"
            caption="位置"
            :selected="location"
            @select="location=$event"
          />
          <ReferencePicker
            kind="route-equipment"
            caption="设备"
            :selected="machine"
            @select="machine=$event"
          />
          <ReferencePicker
            v-for="(label,key) in roles"
            :key="key"
            kind="person"
            :caption="label"
            :parent-id="org?.id"
            :selected="owners[key]"
            @select="owners[key]=$event"
          />
          <div class="inspection-line">
            <label>分析单元<input
              v-model.trim="model.unit"
              required
            ></label><label>风险事件<input
              v-model.trim="model.event"
              required
            ></label>
            <label>后果<input
              v-model.trim="model.consequence"
              required
            ></label>
            <label>评价方法<select
              v-model="model.method"
              required
              @change="model.factors=[]"
            >
              <option
                v-for="m in board.data.value?.methods?.filter(m=>m.enabled)"
                :key="m.code"
                :value="m.code"
              >{{ m.name }}</option>
            </select></label>
            <template v-if="model.factors">
              <label
                v-for="(name,index) in method?.factors"
                :key="index"
              >{{ name }}
                <select
                  v-model="model.factors[index]"
                  required
                ><option
                  v-for="v in method?.choices?.[index]"
                  :key="v"
                  :value="v"
                >{{ v }}</option></select>
              </label>
            </template>
          </div>
          <label>措施分类<select
            v-model="model.measure.category"
            required
          ><option value="ENGINEERING">工程技术</option><option value="MAINTENANCE">维护保养</option>
            <option value="OPERATION">操作行为</option><option value="EMERGENCY">应急</option><option value="MANAGEMENT">管理</option></select></label>
          <label>措施内容<textarea
            v-model.trim="model.measure.content"
            required
          /></label>
          <label>关联目标<select v-model="model.measure.referenceType"><option :value="undefined">无</option><option value="EQUIPMENT">设备</option><option value="INTERLOCK">联锁</option><option value="SAFETY_ACCESSORY">安全附件</option></select></label>
          <label v-if="model.measure.referenceType">目标编号<input
            v-model.trim="model.measure.reference"
            required
          ></label>
          <button>计算等级并保存</button>
        </form>
      </details>
      <details>
        <summary>风险四色图</summary>
        <template v-if="can('map')">
          <label>厂区图<input
            type="file"
            accept="image/jpeg,image/png"
            @change="loadMap"
          ></label>
          <ReferencePicker
            kind="location"
            caption="标注位置"
            :selected="area"
            @select="area=$event;vertices=[]"
          />
          <p>选择位置后，在图上依次点选区域边界。</p>
          <button @click="vertices.pop()">
            撤回一点
          </button>
          <button
            :disabled="vertices.length<3 || !area"
            @click="areas.push({location:area?.id,polygon:vertices});vertices=[]"
          >
            完成区域
          </button>
          <button @click="areas.pop()">
            移除末区
          </button>
          <button
            :disabled="!areas.length||!image"
            @click="saveMap"
          >
            保存分区
          </button>
        </template>
        <div
          v-if="url"
          class="map"
        >
          <img
            :src="url"
            alt="厂区平面图"
          >
          <svg
            viewBox="0 0 1 1"
            preserveAspectRatio="none"
            @click="mark"
          >
            <polygon
              v-for="(r,i) in areas"
              :key="i"
              :points="r.polygon?.map(p=>p.join(',')).join(' ')"
              :fill="colors[region(r.location)]??'#808080'"
              fill-opacity=".52"
            >
              <title>{{ names[region(r.location)]??"未评价" }}</title>
            </polygon>
            <polyline
              :points="vertices.map(p=>p.join(',')).join(' ')"
              stroke="black"
              stroke-width=".003"
              fill="none"
            />
          </svg>
        </div>
        <span
          v-for="(name,i) in names"
          :key="name"
          :style="{borderLeft:'12px solid '+colors[i]}"
        > {{ name }}风险　</span>灰色为未评价
      </details>
      <section
        v-if="selected"
        class="inspection-panel inspection-stack"
      >
        <h2>排查计划 · {{ selected.detail?.measure.content }}</h2>
        <p>填写巡检目标、周期和执行岗位，也可以从已有排程带入。排查使用独立编码，改排会撤回未开始的任务。</p>
        <label>查找排程<input v-model.trim="query"></label>
        <label>参考排程<select v-model="planId"><option value="">从空白排程填写</option><option
          v-for="p in plans.data.value?.items"
          :key="p.id"
          :value="p.id"
        >{{ p.definition?.name }} · {{ p.definition?.frequency.kind }}</option></select></label>
        <PlanEditor
          v-if="!original"
          :key="planId"
          :original="source"
          risk-draft
          @save="choosePlan"
        />
        <form
          v-else
          class="inspection-stack"
          @submit.prevent="sync"
        >
          <p>{{ original.code }} · {{ original.name }} · {{ original.frequency.kind }}</p>
          <button
            type="button"
            @click="original=undefined"
          >
            重新填写排程
          </button>
          <ReferencePicker
            v-if="!selected.detail?.target.equipment"
            kind="route-equipment"
            caption="排查设备"
            :selected="machine"
            @select="machine=$event"
          />
          <label>检查内容<select
            v-model="checkId"
            required
          ><option
            v-for="item in items.data.value?.items"
            :key="item.id"
            :value="item.id"
          >{{ item.item?.name }}</option></select></label>
          <button>保存并同步巡检</button>
        </form>
        <button
          type="button"
          @click="selected=undefined"
        >
          取消
        </button>
      </section>
      <section
        v-for="line in board.data.value?.measures"
        :key="line.id"
        class="inspection-panel inspection-stack"
      >
        <h2>{{ line.detail?.target.name }} / {{ line.detail?.unit }} · {{ line.detail?.event }}</h2>
        <p>{{ line.detail?.method }} · {{ line.score }} 分 · {{ names[grade.indexOf(line.level??"")] }}风险 · 对象最高为{{ names[grade.indexOf(line.highest??"")] }}风险</p>
        <p>{{ line.detail?.consequence }} · {{ line.detail?.measure.content }}</p>
        <div class="inspection-line">
          <button
            v-if="can('sync-check-plan')"
            @click="selected=line;planId='';checkId='';original=undefined;machine=undefined"
          >
            {{ line.plan?"改排":"安排" }}巡检
          </button>
          <RouterLink
            v-if="line.plan"
            to="/inspection/tasks"
          >
            巡检任务
          </RouterLink>
          <button
            v-if="line.plan && can('check-records')"
            @click="record=line.id??'';checks.refresh()"
          >
            排查记录
          </button>
        </div>
        <div v-if="line.id===record">
          <p v-if="checks.data.value?.length===0">
            当前没有对应的检查记录。
          </p>
          <div
            v-for="r in checks.data.value"
            :key="r.id"
          >
            {{ formatDateTime(r.recordAt) }} · {{ r.itemCode }} · {{ r.valueNum ?? r.valueInt ?? r.valueText ?? r.observeResult }} · {{ r.level }}
            <span v-if="r.timeSuspect">时间存疑</span>
            <PhotoEvidence :file-ids="r.photoIds??[]" />
            <RouterLink to="/inspection/anomalies">
              查异常并转隐患
            </RouterLink>
          </div>
        </div>
      </section>
    </fieldset>
  </main>
</template>
<style scoped>
.map{position:relative;max-width:1000px}
.map img{width:100%;display:block}
.map svg{position:absolute;inset:0;width:100%;height:100%}
</style>
