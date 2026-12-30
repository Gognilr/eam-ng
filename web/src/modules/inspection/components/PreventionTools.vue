<script setup lang="ts">
import { reactive, ref } from "vue";
import type { InspectionSchema as S } from "@/api/inspection";
import { fieldWrite, readField } from "../field";
import { useInspectionRead } from "../requests";
import { formatDateTime } from "@/utils/date-time";
import AnomalyPhotos from "./AnomalyPhotos.vue";
import GovernanceAttachment from "./GovernanceAttachment.vue";

const props=defineProps<{tools:S["HazardTools"]}>();
const emit=defineEmits<{refresh:[]}>();
const can=(key:string)=>props.tools.availableActions?.includes(key);
const write=fieldWrite();
const visit=reactive({title:"",kind:"GOVERNMENT",organization:"",reference:"",date:"",inspectors:""});
const selected=ref<S["VisitView"]>();
const code=ref("");
const issue=ref("");
const location=ref(false);
const criterion=ref<S["Criterion"]>();
const photos=ref<S["HazardPhoto"][]>([]);
const uploading=ref(false);
const feedbackId=ref<string>();
const feedback=useInspectionRead(()=>feedbackId.value?"hazard/ext-inspections/"+feedbackId.value+"/feedback":undefined,readField<S["HazardFeedback"]>);
const period=ref("");
const periodKey=ref<string>();
const ranking=useInspectionRead(()=>periodKey.value?"hazard/act/rankings?period="+encodeURIComponent(periodKey.value):undefined,readField<S["ActSheet"]>);
function save(path:string,body:unknown){
  void write.send("hazard/"+path,body,()=>emit("refresh"));
}
function handle(item:S["VisitView"],action:string){
  if(action==="add-issue"){ selected.value=item; return; }
  if(action==="feedback"){feedbackId.value=item.id;return;}
  save("ext-inspections/"+item.id+"/actions/"+action+"?version="+item.version,{});
}
function addIssue(){
  if(!selected.value || !photos.value.length)return;
  save("ext-inspections/"+selected.value.id+"/issues",{version:selected.value.version,report:{code:code.value,description:issue.value,location:location.value,photos:photos.value,draft:false}});
}
const names:Record<string,string>={"add-issue":"增加问题",start:"开始整改","generate-feedback":"生成整改反馈",feedback:"查看反馈",close:"关闭检查"};
function exportRows(){
  const sheet=ranking.data.value;
  if(!sheet?.rows)return;
  const data=["名次,上报人编号,积分,上报数,有效数",...sheet.rows.map((r,i)=>[i+1,r.user,r.points,r.reports,r.valid].join(","))].join("\r\n");
  const a=document.createElement("a");
  a.href=URL.createObjectURL(new Blob(["\ufeff",data],{type:"text/csv;charset=utf-8"}));
  a.download="隐患评选-"+sheet.period+".csv";
  a.click();
  URL.revokeObjectURL(a.href);
}
</script>
<template>
  <div class="inspection-stack">
    <RouterLink
      v-if="can('risk')"
      to="/hazard/risk"
    >
      风险分级与排查
    </RouterLink>
    <p
      v-if="write.failure.value"
      role="alert"
    >
      {{ write.failure.value }}
    </p>
    <fieldset :disabled="write.busy.value || write.conflict.value">
      <details v-if="can('edit-criteria')">
        <summary>核对重大隐患判定标准</summary>
        <button @click="criterion={enabled:false}">
          新增条目
        </button>
        <div
          v-for="c in tools.criteria"
          :key="c.code"
          class="inspection-line"
        >
          <button @click="criterion={...c}">
            {{ c.code }} · {{ c.enabled?'已启用':'停用' }}
          </button>{{ c.standard }} · {{ c.content }}
        </div>
        <form
          v-if="criterion"
          class="inspection-stack"
          @submit.prevent="save('major-criteria',criterion)"
        >
          <label>编码<input
            v-model.trim="criterion.code"
            required
            :readonly="criterion.version!=null"
          ></label>
          <label>依据版本<input
            v-model.trim="criterion.standard"
            required
          ></label>
          <label>核定原文<textarea
            v-model.trim="criterion.content"
            required
          /></label>
          <label><input
            v-model="criterion.enabled"
            type="checkbox"
          >已核对原文并启用</label>
          <button>保存判定依据</button>
        </form>
      </details>
      <details v-if="can('create-inspection')">
        <summary>外部检查与整改反馈</summary>
        <form
          class="inspection-line"
          @submit.prevent="save('ext-inspections',visit)"
        >
          <label>检查主题<input
            v-model.trim="visit.title"
            required
          ></label>
          <label>来源<select v-model="visit.kind"><option value="GOVERNMENT">政府</option><option value="PARK">园区</option><option value="GROUP">集团</option><option value="OTHER">其他</option></select></label>
          <label>单位<input
            v-model.trim="visit.organization"
            required
          ></label>
          <label>检查文号<input
            v-model.trim="visit.reference"
            required
          ></label>
          <label>日期<input
            v-model="visit.date"
            type="date"
            required
          ></label>
          <label>检查人<input
            v-model.trim="visit.inspectors"
            required
          ></label><button>登记检查</button>
        </form>
        <section
          v-for="item in tools.inspections"
          :key="item.id"
          class="inspection-stack"
        >
          <h3>{{ item.visit?.title }} · {{ item.visit?.reference }} · {{ item.visit?.date }}</h3>
          <div class="inspection-line">
            <RouterLink
              v-for="(id,i) in item.issues"
              :key="id"
              :to="'/hazard/hazards/'+id"
            >
              问题 {{ i+1 }}
            </RouterLink>
            <button
              v-for="a in item.availableActions"
              :key="a"
              :disabled="uploading"
              @click="handle(item,a)"
            >
              {{ names[a] }}
            </button>
          </div>
        </section>
        <form
          v-if="selected"
          class="inspection-stack"
          @submit.prevent="addIssue"
        >
          <h3>登记问题 · {{ selected.visit?.title }}</h3>
          <label><input
            v-model="location"
            type="checkbox"
          >按位置登记</label>
          <label>{{ location?"位置位号":"设备编码" }}<input
            v-model.trim="code"
            required
          ></label>
          <label>问题描述<textarea
            v-model.trim="issue"
            required
          /></label>
          <AnomalyPhotos
            v-model="photos"
            v-model:uploading="uploading"
          />
          <button :disabled="uploading || !photos.length">
            作为外部检查隐患登记
          </button>
        </form>
        <p
          v-if="feedback.failure.value"
          role="alert"
        >
          {{ feedback.failure.value }}
        </p>
        <article
          v-if="feedback.data.value"
          class="feedback"
        >
          <h2>整改反馈报告 · {{ feedback.data.value.visit?.title }}</h2>
          <p>{{ feedback.data.value.visit?.organization }} · {{ feedback.data.value.visit?.reference }} · {{ feedback.data.value.visit?.date }}</p>
          <section
            v-for="item in feedback.data.value.issues"
            :key="item.original?.id"
          >
            <h3>{{ item.original?.no }} {{ item.original?.description }}</h3>
            <p>措施 {{ item.original?.measures }}</p>
            <p
              v-for="step in item.history"
              :key="step.version"
            >
              {{ formatDateTime(step.at) }} · {{ step.note }}
            </p>
            <div class="pair">
              <div>
                <GovernanceAttachment
                  v-for="(file,n) in item.original?.photoIds"
                  :id="file"
                  :key="file"
                  :caption="'整改前 · '+(n+1)"
                  inline
                />
              </div>
              <div>
                <GovernanceAttachment
                  v-for="(file,n) in item.after"
                  :id="file"
                  :key="file"
                  :caption="'整改后 · '+(n+1)"
                  inline
                />
              </div>
            </div>
          </section>
          <p>生成于 {{ formatDateTime(feedback.data.value.generatedAt) }}</p>
        </article>
      </details>
      <details v-if="can('rankings')">
        <summary>上报评选 · 月度、季度、年度</summary>
        <label>期间<input
          v-model.trim="period"
          placeholder="2026-12、2026-Q4 或 2026"
        ></label>
        <button @click="periodKey=period; ranking.refresh()">
          查看排名
        </button>
        <button
          v-if="can('generate-ranking')"
          @click="write.send('hazard/act/rankings/actions/generate-ranking?period='+encodeURIComponent(period),{},()=>{periodKey=period;ranking.refresh()})"
        >
          归档已结束期间
        </button>
        <p role="alert">
          {{ ranking.failure.value }}
        </p>
        <template v-if="ranking.data.value">
          <button @click="exportRows">
            导出 {{ ranking.data.value.period }} 评选名单
          </button>
          <ol>
            <li
              v-for="r in ranking.data.value.rows"
              :key="r.user"
            >
              {{ r.user }} · {{ r.points }} 分 · 有效 {{ r.valid }} / {{ r.reports }}
            </li>
          </ol>
        </template>
      </details>
    </fieldset>
  </div>
</template>
<style scoped>
.feedback {max-width:210mm;padding:10mm;background:white;color:#1c1d1a}
.pair {display:grid;grid-template-columns:1fr 1fr;gap:6mm}
.feedback section {break-inside:avoid;border-top:1px solid currentColor}
</style>
