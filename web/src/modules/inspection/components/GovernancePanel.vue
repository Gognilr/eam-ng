<script setup lang="ts">
import { computed, ref } from "vue";
import type { InspectionSchema as S } from "@/api/inspection";
import { rawRequest } from "@/api/client";
import { formatDateTime } from "@/utils/date-time";
import { useInspectionRead, useInspectionWrite } from "../requests";
import { readField, factoryTime } from "../field";
import ReferencePicker from "./ReferencePicker.vue";
import type { Choice } from "../references";
import AnomalyPhotos from "./AnomalyPhotos.vue";
import GovernanceAttachment from "./GovernanceAttachment.vue";
import PhotoEvidence from "./PhotoEvidence.vue";

const props = defineProps<{ row:S["HazardView"]; tools:S["HazardTools"]; levels:S["HazardChoice"][] }>();
const emit = defineEmits<{ saved:[S["HazardReceipt"]] }>();
const labels:Record<string,string> = {
  approval:"方案审批回执","work-return":"整改目标回执", "verify":"核实定级", report:"上报",
  "confirm-major":"确认为重大", downgrade:"调整为一般", "reject-major":"否决并冲销",
  "submit-plan":"提交治理方案", "record-temp-measures":"登记临时措施", reassign:"改派",
  "convert-project":"转工程立项", "convert-work":"转整改工单", "convert-backlog":"转停机待办", complete:"完成整改", "add-photos":"补充整改照片",
  accept:"签名验收", "accept-fail":"退回整改", "evaluate-pass":"评估合格", "evaluate-fail":"评估退回", "rate-act":"上报评级",
};
function basis(item:S["HazardTrail"]):string[]{
  if(!item.evidence)return [];
  try{
    const evidence=JSON.parse(item.evidence) as { plan?:{commitments?:string[]}; level?:string };
    if(item.action==="confirm-major"&&Array.isArray(evidence))
      return (evidence as S["Criterion"][]).map(c=>[c.standard,c.code,c.content].join(" · "));
    if(item.action==="submit-plan")return evidence.plan?.commitments?.map((text,i)=>fields[i]+" · "+text)??[];
    if(item.action==="rate-act"||item.action==="downgrade")return ["级别 · "+evidence.level];
  }catch{return ["未能读取办理依据，请重新读取原件。"];}
  return [];
}
const open = ref(false);
const history = useInspectionRead(() => open.value ? "hazard/hazards/"+props.row.id : undefined, readField<S["HazardHistory"]>);
const write = useInspectionWrite();
const form = ref("");
const note = ref("");
const level = ref("");
const chosen = ref<string[]>([]);
const fields = ["责任","资金","措施","时限","应急预案"];
const commitments = ref(fields.map(() => ""));
const unit = ref<Choice>();
const person = ref<Choice>();
const due = ref("");
const files = ref<S["HazardPhoto"][]>([]);
const uploading = ref(false);
const password = ref("");
const stop = ref("UNIT");
const hours = ref<number>();
const cost = ref<number>();
const options = computed(() => history.data.value?.original?.availableActions?.filter(a => labels[a]) ?? []);
function save(){
  const action = form.value;
  if (!options.value.includes(action) || !props.row.id) return;
  const data = { version: history.data.value?.original?.version, note:note.value || undefined, level:level.value || undefined,
    criteria:action==="confirm-major"?chosen.value:undefined, commitments:action==="submit-plan"?commitments.value:undefined,
    org:unit.value?.id, person:person.value?.id, dueAt:factoryTime(due.value), files:files.value,
    backlog:action==="convert-backlog"?{equipment:props.row.equipmentId,priority:level.value,
      work:{title:note.value,level:"ITEM",stop:stop.value,hours:hours.value,cost:cost.value,permits:[],parts:[]}}:undefined };
  const path="/api/v1/hazard/governance/"+props.row.id+"/actions/"+action;
  const credential=password.value || undefined;
  password.value="";
  void write.submit({path,data},(key,signal)=>rawRequest<S["HazardReceipt"]>(path,{
    method:"POST",headers:{"Content-Type":"application/json","Idempotency-Key":key},signal,body:JSON.stringify({data,credential}),
  }),receipt=>emit("saved",receipt));
}
function cancel(){
  form.value=note.value=level.value=due.value=password.value="";
  files.value=[]; chosen.value=[]; commitments.value=fields.map(()=>"");
  person.value=unit.value=undefined;
  write.reset();
}
</script>
<template>
  <div class="inspection-stack">
    <button
      v-if="!open"
      @click="open=true"
    >
      治理记录与办理
    </button>
    <p
      v-if="history.failure.value || write.failure.value"
      role="alert"
    >
      {{ history.failure.value || write.failure.value }}
    </p>
    <template v-if="history.data.value">
      <p v-if="history.data.value.supervised">
        挂牌督办 · 治理方案已批准
      </p>
      <RouterLink
        v-if="history.data.value.targetType==='PROJECT' && history.data.value.target"
        :to="'/project/projects/'+history.data.value.target"
      >
        查整改项目
      </RouterLink>
      <p v-if="history.data.value.targetType">
        本轮整改来源 {{ history.data.value.targetType }} {{ history.data.value.target || "请在原业务核对" }}
      </p>
      <ol>
        <li
          v-for="item in history.data.value.history"
          :key="item.version"
        >
          {{ formatDateTime(item.at) }} · {{ labels[item.action ?? ""] ?? item.action }} {{ item.note }}
          <span v-if="item.signature">签名记录 {{ item.signature }}</span>
          <p
            v-for="(text,index) in basis(item)"
            :key="index"
          >
            {{ text }}
          </p>
          <template v-if="['submit-plan','evaluate-pass','evaluate-fail'].includes(item.action ?? '')">
            <GovernanceAttachment
              v-for="(file,index) in item.files"
              :id="file"
              :key="file"
              :caption="'附件 '+(index+1)"
            />
          </template>
          <PhotoEvidence
            v-if="['complete','add-photos'].includes(item.action ?? '')"
            :file-ids="item.files ?? []"
          />
        </li>
      </ol>
      <p
        v-for="line in history.data.value.violations"
        :key="line.source"
      >
        {{ line.person }} · {{ line.behavior }} · {{ line.points }} 分 · {{ line.reversed ? "已冲销" : "原账" }} · {{ line.matched ? "一致" : "待对账" }}
      </p>
      <div
        v-if="!form"
        class="inspection-line"
      >
        <button
          v-for="a in options"
          :key="a"
          @click="form=a"
        >
          {{ labels[a] }}
        </button>
        <button @click="open=false">
          收起记录
        </button>
      </div>
      <form
        v-else
        class="inspection-stack"
        @submit.prevent="save"
      >
        <h3>{{ labels[form] }}</h3>
        <template v-if="form==='confirm-major'">
          <p>按核定标准逐条勾选。暂无启用条目时请先核定标准原文。</p>
          <label
            v-for="c in tools.criteria?.filter(c=>c.enabled)"
            :key="c.code"
          >
            <input
              v-model="chosen"
              type="checkbox"
              :value="c.code"
            >{{ c.standard }} · {{ c.code }} {{ c.content }}
          </label>
        </template>
        <label v-if="form==='rate-act'||form==='downgrade'">级别
          <select
            v-model="level"
            required
          >
            <option
              v-for="item in form==='rate-act'?tools.ratings:levels.filter(l=>l.code!=='MAJOR')"
              :key="item.code"
              :value="item.code"
            >{{ item.name }}</option>
          </select>
        </label>
        <template v-if="form==='submit-plan'">
          <label
            v-for="(field,index) in fields"
            :key="field"
          >{{ field }}<input
            v-model.trim="commitments[index]"
            required
          ></label>
        </template>
        <template v-if="form==='reassign'">
          <ReferencePicker
            kind="org"
            caption="责任单位"
            :selected="unit"
            @select="unit=$event; person=undefined"
          />
          <ReferencePicker
            v-if="unit"
            kind="person"
            caption="责任人"
            :parent-id="unit.id"
            :selected="person"
            @select="person=$event"
          />
          <label>期限<input
            v-model="due"
            type="datetime-local"
            required
          ></label>
        </template>
        <label v-if="form==='convert-work'">整改工单类型<select
          v-model="level"
          required
        >
          <option value="FAULT">故障维修</option><option value="SMALL_WORKS">零星工程</option>
        </select></label>
        <template v-if="form==='convert-backlog'">
          <label>优先级编码<input
            v-model.trim="level"
            required
          ></label>
          <label>停机方式<select v-model="stop"><option value="UNIT">装置停车</option><option value="SWITCH">切机</option></select></label>
          <label>预计工时<input
            v-model.number="hours"
            type="number"
            min="0.01"
            step="0.01"
            required
          ></label>
          <label>预计费用<input
            v-model.number="cost"
            type="number"
            min="0"
            step="0.01"
            required
          ></label>
        </template>
        <label>办理说明或调整理由<textarea
          v-model.trim="note"
          :required="!['confirm-major','submit-plan','downgrade'].includes(form)"
        /></label>
        <AnomalyPhotos
          v-if="['complete','add-photos','submit-plan','evaluate-pass','evaluate-fail'].includes(form)"
          v-model="files"
          v-model:uploading="uploading"
          :document="!['complete','add-photos'].includes(form)"
        />
        <label v-if="form==='accept'">核对前后照片后输入本人密码签认<input
          v-model="password"
          type="password"
          autocomplete="off"
          required
        ></label>
        <div class="inspection-line">
          <button :disabled="uploading || write.busy.value || write.conflict.value">
            确认{{ labels[form] }}
          </button>
          <button
            type="button"
            :disabled="uploading || write.busy.value"
            @click="cancel(); history.refresh()"
          >
            取消并重读
          </button>
        </div>
      </form>
    </template>
  </div>
</template>
