<script setup lang="ts">
import { computed, ref, watch } from "vue";
import type { components } from "@/api/generated/schema";
import { rawRequest } from "@/api/client";
import { errorMessage } from "@/api/problem";
import { label } from "./professional";
type M=components["schemas"];
const props=defineProps<{file:M["SpecFile"],action:string}>();
const emit=defineEmits<{submit:[input:M["SpecInput"],proof:File|undefined],cancel:[]}>();
const plan=props.file.plan??{}, k=plan.kind??"", a=props.action;
const measuring=["record","recheck"].includes(a);
const person=a==="weld"||a==="repair"&&k==="WELD"||a==="report";
const date=ref(new Date(Date.now()+8*3600000).toISOString().slice(0,16));
const form=ref<M["SpecInput"]>({version:props.file.version,code:plan.code,method:a==="report"?props.file.method:a==="commission"?undefined:plan.method,
  segment:plan.segment,unit:k==="RAD"?undefined:plan.unit,agency:plan.agency});
const readings=ref<number[]>([]),checks=ref<boolean[]>([]);
const requiresReport=a==="report"||measuring&&(!!plan.agency||k==="LIGHTNING");
const proof=ref<File>();
const people=ref<M["SpecPerson"][]>([]),warning=ref("");
const hasItems=measuring&&["ELEC","LIGHTNING","UPS"].includes(k)&&!(plan.agency&&k==="ELEC");
const instrument=measuring&&(["TML","LDAR","RAD","LIGHTNING"].includes(k)||!plan.agency&&["UPS","ELEC"].includes(k));
const observed=computed(()=>date.value?new Date(date.value+"+08:00").toISOString():"");
watch(date,async (d,_,onCleanup)=>{
  if(!person)return;
  let active=true;onCleanup(()=>{active=false;});
  form.value.person=undefined;people.value=[];warning.value="";
  if(!d)return;
  try{
    const result=await rawRequest<M["SpecPerson"][]>("/api/v1/specialty/records/"+props.file.id+
      "/candidates?day="+d.slice(0,10)+"&welding="+(a!=="report"),{method:"GET",cache:"no-store"});
    if(active){people.value=result;if(!result.length)warning.value="该日期没有符合资格的人员";}
  }catch(e){if(active)warning.value=errorMessage(e);}
},{immediate:true});
function selectProof(event:Event){proof.value=(event.target as HTMLInputElement).files?.[0];}
function submit(){
  emit("submit",{...form.value,observed:observed.value,readings:hasItems?readings.value:undefined,
    checks:measuring&&k==="INTERLOCK"?checks.value:undefined},proof.value);
}
</script>
<template>
  <form
    class="inputs"
    @submit.prevent="submit"
  >
    <h3>{{ label(a) }} · {{ plan.code }}</h3>
    <label>发生时间（北京时间）<input
      v-model="date"
      type="datetime-local"
      required
    ></label>
    <label v-if="instrument||a==='report'">计量项目 ID<input
      v-model.trim="form.instrument"
      :required="instrument"
    ></label>
    <template v-if="hasItems">
      <label
        v-for="(item,i) in plan.standards"
        :key="i"
      >{{ item.item }}（{{ item.unit }}）
        <input
          v-model.number="readings[i]"
          type="number"
          step="any"
          required
        >
        <small>合格范围 {{ item.low??"不限" }} ～ {{ item.high??"不限" }}</small></label>
    </template>
    <template v-if="measuring && k==='INTERLOCK'">
      <label
        v-for="(item,i) in plan.checklist"
        :key="i"
      >{{ item }}
        <select
          v-model="checks[i]"
          required
        ><option :value="true">合格</option><option :value="false">不合格</option></select></label>
    </template>
    <label v-if="(measuring&&['TML','LDAR','RAD'].includes(k))||a==='dose'">
      {{ a==="dose"?"个人剂量":k==="RAD"?"剂量率":k==="TML"?"实测厚度 · "+plan.segment+" / "+plan.method:"检测浓度" }} {{ form.unit }}
      <input
        v-model.number="form.value"
        type="number"
        step="any"
        min="0"
        required
      ></label>
    <template v-if="measuring&&k==='TML'&&plan.area==='COKE_DRUM'">
      <label>变形测点<input
        v-model.trim="form.point"
        required
      ></label>
      <label>鼓胀变形（{{ plan.unit }}）<input
        v-model.number="form.swell"
        type="number"
        step="any"
        required
      ></label>
    </template>
    <template v-if="a==='rebase'">
      <label>区段<input
        v-model.trim="form.segment"
        required
      ></label><label>厚度单位<input
        v-model.trim="form.unit"
        required
      ></label>
      <label>测厚方法<input
        v-model.trim="form.method"
        required
      ></label><label>投用日期<input
        v-model="form.baseline"
        type="date"
        required
      ></label>
      <label>原始厚度<input
        v-model.number="form.original"
        type="number"
        step="any"
        required
      ></label>
      <label>最小允许厚度<input
        v-model.number="form.minimum"
        type="number"
        step="any"
        required
      ></label>
      <label>下次检测<input
        v-model="form.due"
        type="date"
        required
      ></label>
    </template>
    <label v-if="a==='order'">工单类型<select
      v-model="form.orderType"
      required
    >
      <option value="FAULT">故障维修</option><option value="SMALL_WORKS">小型工程</option></select></label>
    <template v-if="a==='delay'">
      <label>停机条件<select
        v-model="form.stop"
        required
      ><option value="UNIT">装置停机</option><option value="SWITCH">设备切换</option></select></label>
      <label>优先级编码<input
        v-model.trim="form.priority"
        required
      ></label>
      <label>预计工时<input
        v-model.number="form.hours"
        type="number"
        step="any"
        required
      ></label>
      <label>预估费用<input
        v-model.number="form.cost"
        type="number"
        step="any"
        min="0"
        required
      ></label>
    </template>
    <label v-if="['request-change','draft','execute','verify'].includes(a)">定值及单位<input
      v-model.trim="form.setting"
      required
    ></label>
    <label v-if="a==='apply-change'">已批准的 MOC 原件版本<input
      v-model.number="form.mocVersion"
      type="number"
      min="0"
      required
    ></label>
    <label v-if="a==='battery'||measuring&&k==='RAD'">{{ a==="battery"?"电池编号":"监测点" }}<input
      v-model.trim="form.point"
      required
    ></label>
    <label v-if="k==='RAD'&&(measuring||a==='dose')">计量单位<input
      v-model.trim="form.unit"
      required
    ></label>
    <label v-if="a==='dose'">辐射工作人员 ID<input
      v-model.trim="form.person"
      required
    ></label>
    <template v-if="a==='license'">
      <label>许可编号<input
        v-model.trim="form.license"
        required
      ></label><label>许可范围<input
        v-model.trim="form.coverage"
        required
      ></label>
    </template>
    <label v-if="a==='dose'||a==='license'">到期日<input
      v-model="form.expires"
      type="date"
      required
    ></label>
    <label v-if="a==='source-state'">状态<select
      v-model="form.conclusion"
      required
    >
      <option
        v-for="state in ['IN_USE','STORED','RETURNED','RETIRED']"
        :key="state"
        :value="state"
      >{{ label(state) }}</option></select></label>
    <template v-if="a==='commission'">
      <label>委托来源<select
        v-model="form.sourceType"
        required
      ><option value="WO">工单</option>
        <option value="PROJECT">工程项目</option><option value="COMPLIANCE">特种设备检验</option></select></label>
      <label>来源 ID<input
        v-model.trim="form.source"
        required
      ></label>
      <label>来源版本<input
        v-model.number="form.sourceVersion"
        type="number"
        required
        min="0"
      ></label>
      <label>检测方法<input
        v-model.trim="form.method"
        required
      ></label><label>执行标准<input
        v-model.trim="form.standard"
        required
      ></label>
      <label>比例（%）<input
        v-model.number="form.ratio"
        type="number"
        min="0"
        max="100"
        step="any"
        required
      ></label>
      <label>执行单位<input
        v-model.trim="form.agency"
        required
      ></label>
    </template>
    <label v-if="a==='report'||a==='commission'">{{ a==="report"?"评定":"合格" }}级别<input
      v-model.trim="form.grade"
      required
    ></label>
    <label v-if="person">{{ a==="report"?"检测人员":"焊工" }}
      <select
        v-model="form.person"
        required
      ><option
        v-for="p in people"
        :key="p.id"
        :value="p.id"
      >{{ p.name }}</option></select>
      <small v-if="warning">{{ warning }}</small></label>
    <label v-if="a==='report'||measuring&&(k==='RAD'||k==='ELEC'&&plan.agency)">结论
      <select
        v-model="form.conclusion"
        required
      ><option value="PASS">合格</option><option value="FAIL">不合格</option></select></label>
    <template v-if="measuring||requiresReport||['license','heat','battery','dose'].includes(a)">
      <label>报告编号<input
        v-model.trim="form.report"
        :required="requiresReport"
      ></label>
      <label>报告或证明原件<input
        type="file"
        accept="application/pdf,image/jpeg,image/png"
        :required="requiresReport"
        @change="selectProof"
      ></label>
    </template>
    <label>{{ a==="delay"?"延期理由":"办理说明、异常及措施" }}<textarea
      v-model.trim="form.note"
      rows="2"
      required
    /></label>
    <footer>
      <button
        class="primary"
        :disabled="person&&!form.person"
      >
        保存并回读
      </button><button
        type="button"
        @click="emit('cancel')"
      >
        取消
      </button>
    </footer>
  </form>
</template>
