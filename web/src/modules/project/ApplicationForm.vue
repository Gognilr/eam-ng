<script setup lang="ts">
import { computed, reactive, ref } from "vue";
import { useRoute } from "vue-router";
import type { components } from "@/api/generated/schema";
import ReferencePicker from "../inspection/components/ReferencePicker.vue";
import { names, label } from "./labels";
type S=components["schemas"];
const props=defineProps<{action:string;moc:boolean;register?:S["ProjectBoard"];changes?:S["MocBoard"];
  project?:S["ProjectView"];change?:S["MocView"];busy:boolean}>();
const emit=defineEmits<{save:[object];cancel:[]}>();
const route=useRoute();
const op=props.action, f=props.project?.file, m=props.change?.file;
const draft=reactive<S["MocDraft"]>({equipment:m?.equipment,location:m?.location,title:m?.title,type:m?.type,
  content:m?.content,reason:m?.reason,temporary:m?.temporary,expireOn:m?.expireOn,emergency:m?.emergency,
  affectsSis:m?.affectsSis,affected:(m?.affected??[]).map(a=>({...a}))});
const app=reactive<S["ProjectApplication"]>({equipment:f?.equipment??route.query.equipment?.toString(),location:f?.location,title:f?.title,
  type:f?.type,necessity:f?.necessity,estimate:f?.estimate,manager:f?.manager,start:f?.start,end:f?.end,
  extra:{...f?.extra},backlog:route.query.backlog?.toString(),backlogVersion:route.query.rev?Number(route.query.rev):undefined});
const fields=computed(()=>f?.settings?.fields??props.register?.types?.find(t=>t.code===app.type)?.fields??[]);
const c=reactive<S["ProjectCommand"]>({flag:false});
const options=ref(""), lines=ref(""), code=ref(""), people=ref(""), template=ref(""), extension=ref("");
const risks=ref<S["MocRisk"][]>(m?.risks?.length?m.risks.map(r=>({...r})):[{}]);
const checks=ref<S["MocCheckResult"][]>((m?.checklist??[]).map((item,i)=>({item,...m?.verification?.[i]})));
const task=reactive<S["MocTask"]>({});
const config=ref<S["ProjectType"]>({version:-1,enabled:true,numbering:"PROJECT",progress:"MILESTONE",fields:[],requiredDocs:[]});
const stages=["APPLY","APPROVAL","DESIGN","TENDER","PREPARE","EXECUTE","MID_ACCEPT","FINAL_ACCEPT","HANDOVER","POST_EVAL"];
const enabled=ref([...stages]), docs=ref(""), custom=ref("");
const split=(s:string)=>s.split(/[,，\s]+/).filter(Boolean);
function typeSelected(){
  const t=props.register?.types?.find(t=>t.code===options.value);
  config.value=t?{...t}:{version:-1,enabled:true,numbering:"PROJECT",progress:"MILESTONE"};
  enabled.value=t?.stages?[...t.stages]:[...stages];docs.value=t?.requiredDocs?.join("\n")??"";custom.value=t?.fields?.join("\n")??"";
}
function mark(){
  const x=f?.milestones?.find(r=>r.id===c.target);
  c.date=x?.planned;c.actual=x?.actual;c.percent=x?.percent;c.note=x?.title;
}
function send(){
  if(op==="configure")return emit("save",{...config.value,stages:stages.filter(t=>enabled.value.includes(t)),fields:split(custom.value),requiredDocs:split(docs.value)});
  if(op==="template")return emit("save",{code:code.value,items:lines.value.split("\n").filter(Boolean),
    version:props.changes?.templates?.find(t=>t.code===code.value)?.version??-1});
  if(op==="edit"||op==="create"){
    const input=props.moc?{...draft,expireOn:draft.temporary?draft.expireOn:undefined}:app;
    return emit("save",op==="create"?input:props.moc?{draft:input}:{application:input});
  }
  if(props.moc)return emit("save",{note:c.note,task:op==="task"?task:undefined,taskId:c.target,
    risks:op==="assessed"?risks.value:undefined,template:template.value,extension:extension.value,checks:checks.value});
  if(op==="review")c.sourceVersion=f?.reviews?.at(-1)?.revision;
  if(op==="progress")c.sourceVersion=props.project?.orders?.find(w=>w.id===f?.items?.find(i=>i.id===c.item)?.order)?.version;
  if(op==="briefing")c.people=split(people.value);
  emit("save",c);
}
const note:Record<string,string>={assessed:"评估结论",done:"完成依据","restore-done":"恢复任务与结果",extend:"延期原因",
  cancel:"取消原因",design:"技术方案与图纸依据",proposal:"施工方案与版本说明",review:"审查意见",briefing:"交底内容",
  "return-stage":"退回原因",suspend:"暂停原因",resume:"恢复原因",milestone:"里程碑名称",subitem:"分项名称",
  change:"技术变更或工程量变化",allocate:"归属依据",intermediate:"报验内容及见证记录","safety-note":"安全检查情况"};
</script>
<template>
  <form @submit.prevent="send">
    <h2>{{ names[op] }}</h2>
    <fieldset :disabled="busy">
      <template v-if="op==='configure'">
        <label>选择类型<select
          v-model="options"
          @change="typeSelected"
        ><option value="">新增类型</option>
          <option
            v-for="t in register?.types"
            :key="t.code"
            :value="t.code"
          >{{ t.name }}</option></select></label>
        <label>类型编码<input
          v-model.trim="config.code"
          :readonly="!!options"
          required
        ></label>
        <label>名称<input
          v-model.trim="config.name"
          required
        ></label>
        <label>编号规则<input
          v-model.trim="config.numbering"
          required
        ></label>
        <label>进度方式<select v-model="config.progress"><option value="MILESTONE">里程碑</option><option value="GANTT">网络计划</option></select></label>
        <div>
          <label
            v-for="v in stages"
            :key="v"
          ><input
            v-model="enabled"
            type="checkbox"
            :value="v"
          >{{ label(v) }}</label>
        </div>
        <label><input
          v-model="config.enabled"
          type="checkbox"
        >启用</label>
        <label><input
          v-model="config.needsMoc"
          type="checkbox"
        >触发变更</label>
        <label><input
          v-model="config.designApproval"
          type="checkbox"
        >方案审批</label>
        <label><input
          v-model="config.turnaround"
          type="checkbox"
        >大修管理</label>
        <label><input
          v-model="config.needsPssr"
          type="checkbox"
        >开车前审查</label>
        <label>审查模板<input v-model="config.pssrTemplate"></label>
        <label>扩展字段，每行一项<textarea v-model="custom" /></label>
        <label>必交资料，每行一项<textarea v-model="docs" /></label>
      </template>
      <template v-if="op==='template'">
        <label>模板编码<input
          v-model.trim="code"
          required
          list="templates"
        ></label>
        <datalist id="templates">
          <option
            v-for="t in changes?.templates"
            :key="t.code"
            :value="t.code"
          />
        </datalist>
        <label>验证项，每行一项<textarea
          v-model="lines"
          required
        /></label>
      </template>
      <template v-if="op==='create'||op==='edit'">
        <template v-if="moc">
          <label>名称<input
            v-model.trim="draft.title"
            maxlength="180"
            required
          ></label>
          <label>类型<select
            v-model="draft.type"
            required
          ><option
            v-for="(v,k) in changes?.types"
            :key="k"
            :value="k"
          >{{ v }}</option></select></label>
          <label>设备编号<input
            v-model.trim="draft.equipment"
            :readonly="!!m"
          ></label>
          <label>位置编号<input
            v-model.trim="draft.location"
            :readonly="!!m"
          ></label>
          <label>内容<textarea
            v-model="draft.content"
            required
          /></label><label>原因<textarea
            v-model="draft.reason"
            required
          /></label>
          <label><input
            v-model="draft.affectsSis"
            type="checkbox"
          >涉及安全仪表系统</label>
          <label><input
            v-model="draft.emergency"
            type="checkbox"
          >紧急</label><label><input
            v-model="draft.temporary"
            type="checkbox"
          >临时</label>
          <label v-if="draft.temporary">到期日<input
            v-model="draft.expireOn"
            type="date"
            required
          ></label>
          <p>同类替换不属于变更。另有受影响对象时请逐项增加。</p>
          <div
            v-for="(a,i) in draft.affected"
            :key="i"
          >
            <select
              v-model="a.kind"
              required
              aria-label="对象类别"
            >
              <option value="EQUIPMENT">
                设备
              </option><option value="LOCATION">
                位置
              </option><option value="INTERLOCK">
                联锁
              </option>
              <option value="PROCEDURE">
                规程
              </option><option value="DOCUMENT">
                文件
              </option><option value="DRAWING">
                图纸
              </option>
            </select>
            <label>原件编号<input
              v-model="a.id"
              required
            ></label><label>影响说明<input
              v-model="a.description"
              required
            ></label>
            <button
              type="button"
              @click="draft.affected?.splice(i,1)"
            >
              移除
            </button>
          </div>
          <button
            type="button"
            @click="draft.affected?.push({})"
          >
            增加受影响对象
          </button>
        </template>
        <template v-else>
          <label>项目名称<input
            v-model.trim="app.title"
            required
            maxlength="180"
          ></label>
          <label>类型<select
            v-model="app.type"
            :disabled="!!f"
            required
          ><option
            v-for="t in register?.types?.filter(t=>t.enabled||t.code===app.type)"
            :key="t.code"
            :value="t.code"
          >{{ t.name }}</option></select></label>
          <label>设备编号<input
            v-model.trim="app.equipment"
            :readonly="!!f||!!app.backlog"
          ></label>
          <label>位置编号<input
            v-model.trim="app.location"
            :readonly="!!f"
          ></label>
          <label>项目负责人账号编号<input
            v-model.trim="app.manager"
            required
          ></label>
          <label>必要性<textarea
            v-model="app.necessity"
            required
          /></label>
          <label>预估投资（元）<input
            v-model.number="app.estimate"
            type="number"
            min="0"
            step="0.01"
            required
          ></label>
          <label>计划开始<input
            v-model="app.start"
            type="date"
            required
          ></label><label>计划完成<input
            v-model="app.end"
            type="date"
            required
          ></label>
          <template v-if="app.extra">
            <label
              v-for="field in fields"
              :key="field"
            >{{ field }}<input v-model="app.extra[field]"></label>
          </template>
          <p v-if="app.backlog">
            源待办 {{ app.backlog }} · 第 {{ app.backlogVersion }} 版
          </p>
        </template>
        <div v-if="op==='create'&&!app.backlog">
          <ReferencePicker
            kind="standard-equipment"
            caption="选设备"
            @select="v=>moc?draft.equipment=v.id:app.equipment=v.id"
          />
          <ReferencePicker
            kind="location"
            caption="选位置"
            @select="v=>moc?draft.location=v.id:app.location=v.id"
          />
        </div>
      </template>
      <template v-if="op==='assessed'">
        <p>按 {{ m?.method }} 评估风险</p><div
          v-for="(r,i) in risks"
          :key="i"
        >
          <label>风险<input
            v-model="r.hazard"
            required
          ></label><label>后果<input v-model="r.consequence"></label>
          <label>控制措施<input
            v-model="r.measure"
            required
          ></label><label>责任人编号<input v-model="r.owner"></label>
        </div>
        <button
          type="button"
          @click="risks.push({})"
        >
          增加风险
        </button>
      </template>
      <template v-if="op==='task'">
        <label>任务类别<select
          v-model="task.kind"
          required
        >
          <option
            v-for="(n,k) in {DRAWING_UPDATE:'更新图纸',PROCEDURE_UPDATE:'更新规程',TRAINING:'培训',EQUIPMENT_CHANGE:'设备改造',INTERLOCK_UPDATE:'联锁修改',OTHER:'其他'}"
            :key="k"
            :value="k"
          >{{ n }}</option>
        </select></label>
        <label>任务<input
          v-model="task.content"
          required
        ></label>
        <ReferencePicker
          kind="person"
          caption="选责任人"
          @select="task.owner=$event.id"
        /><label>责任人编号<input
          v-model="task.owner"
          required
        ></label>
        <label>期限<input
          v-model="task.due"
          type="date"
        ></label>
        <label>关联<select
          v-model="task.linkType"
          @change="task.linkId=undefined"
        ><option value="">手工任务</option><option value="WO">工单</option><option value="PROJECT">项目</option></select></label>
        <label v-if="task.linkType">单据编号<input
          v-model="task.linkId"
          required
        ></label>
      </template>
      <label v-if="op==='done'">任务<select
        v-model="c.target"
        required
      ><option
        v-for="t in m?.tasks?.filter(t=>!t.doneAt&&!t.linkId)"
        :key="t.id"
        :value="t.id"
      >{{ t.content }}</option></select></label>
      <label v-if="op==='extend'">延期至<input
        v-model="extension"
        type="date"
        required
      ></label>
      <label v-if="op==='to-verify'">附加检查表<select v-model="template"><option value="">仅基础项</option><option
        v-for="t in changes?.templates"
        :key="t.code"
      >{{ t.code }}</option></select></label>
      <template v-if="op==='verify'||op==='close'">
        <div
          v-for="r in checks"
          :key="r.item"
        >
          <label>{{ r.item }}<select
            v-model="r.result"
            required
          ><option value="OK">通过</option><option value="ISSUE">有问题</option><option value="NA">不适用</option></select></label>
          <label>核验依据<input
            v-model="r.note"
            required
          ></label>
        </div>
      </template>
      <template v-if="!moc">
        <label v-if="['order','progress','intermediate','machine'].includes(op)">分项<select
          v-model="c.item"
          required
        >
          <option
            v-for="i in f?.items"
            :key="i.id"
            :value="i.id"
          >{{ i.title }}</option></select></label>
        <template v-if="op==='subitem'">
          <label>设备编号<input
            v-model="c.equipment"
            required
          ></label><label>停机待办编号<input v-model="c.backlog"></label>
          <label v-if="c.backlog">待办版本<input
            v-model.number="c.sourceVersion"
            type="number"
            min="0"
            required
          ></label>
        </template>
        <template v-if="op==='milestone'">
          <label>里程碑<select
            v-model="c.target"
            @change="mark"
          ><option value="">新增</option><option
            v-for="r in f?.milestones"
            :key="r.id"
            :value="r.id"
          >{{ r.title }}</option></select></label>
          <label>计划日<input
            v-model="c.date"
            type="date"
            required
          ></label><label>实际日<input
            v-model="c.actual"
            type="date"
          ></label>
        </template>
        <label v-if="op==='milestone'||op==='progress'">进度 %<input
          v-model.number="c.percent"
          type="number"
          min="0"
          max="100"
          required
        ></label>
        <label v-if="op==='contract'">原合同<select v-model="c.target"><option value="">新增</option>
          <option
            v-for="r in f?.contracts?.filter(r=>!r.company)"
            :key="r.id"
            :value="r.id"
          >补录 {{ r.number }} 的名录编号</option></select></label>
        <template v-if="op==='contract'&&!c.target">
          <label>合同号<input
            v-model="c.reference"
            required
          ></label><label>中标单位名称<input
            v-model="c.note"
            :required="!c.company"
          ></label>
        </template>
        <label v-if="['contract','machine','briefing','intermediate'].includes(op)">施工单位名录编号<input
          v-model="c.company"
          :required="op!=='contract'||!!c.target"
        ></label>
        <label v-if="op==='design'">图纸或预算备注<input v-model="c.reference"></label>
        <label v-if="['design','change'].includes(op)||(op==='contract'&&!c.target)">{{ op==='design'?'预算总额':op==='contract'?'合同金额':'金额变化' }}（元）
          <input
            v-model.number="c.amount"
            type="number"
            step="0.01"
            required
          ></label>
        <label v-if="op==='review'">结论<select
          v-model="c.kind"
          required
        ><option value="APPROVED">通过</option><option value="RETURNED">退回重报</option></select></label>
        <template v-if="op==='briefing'">
          <label>类别<select
            v-model="c.kind"
            required
          ><option value="TECH">技术交底</option><option value="SAFETY">安全交底</option></select></label>
          <label>现场人员编号，每行一人<textarea
            v-model="people"
            required
          /></label>
        </template>
        <template v-if="op==='machine'">
          <label>物资单编号<input
            v-model="c.target"
            required
          ></label><label>物资行编号<input
            v-model="c.person"
            required
          ></label><label>机具序列号<input
            v-model="c.reference"
            required
          ></label>
        </template>
        <template v-if="op==='change'">
          <label>种类<select
            v-model="c.kind"
            required
          ><option value="DESIGN">设计变更</option><option value="VISA">现场签证</option></select></label>
          <label v-if="c.kind==='DESIGN'"><input
            v-model="c.flag"
            type="checkbox"
          >涉及工艺或设备技术变更，发起变更管理</label>
          <label v-if="c.kind==='VISA'">合同<select
            v-model="c.target"
            required
          ><option
            v-for="r in f?.contracts"
            :key="r.id"
            :value="r.id"
          >{{ r.number }}</option></select></label>
        </template>
        <label v-if="op==='intermediate'||c.kind==='VISA'">施工方签认人编号<input
          v-model="c.person"
          required
        ></label>
        <template v-if="op==='intermediate'">
          <label>验收类别<select
            v-model="c.kind"
            required
          >
            <option value="HIDDEN">隐蔽工程</option><option>H</option><option>W</option><option>R</option></select></label>
          <label>验收结论<select
            v-model="c.reference"
            required
          ><option value="PASSED">通过</option><option value="FAILED">退回</option></select></label>
        </template>
        <label v-if="op==='submit-change'||op==='cancel-change'">原单<select
          v-model="c.target"
          required
        >
          <option
            v-for="r in f?.changes?.filter(r=>r.status==='DRAFT')"
            :key="r.id"
            :value="r.id"
          >{{ r.no }} · {{ r.note }}</option></select></label>
        <template v-if="op==='allocate'">
          <label>费用行<select
            v-model="c.target"
            required
          >
            <option
              v-for="l in project?.expenses?.lines?.filter(l=>l.kind!=='合同参考')"
              :key="l.id"
              :value="l.id"
            >{{ l.reference }} · {{ l.kind }} · {{ l.amount }}</option></select></label>
          <label>参照合同<select
            v-model="c.item"
            required
          ><option
            v-for="r in f?.contracts"
            :key="r.id"
            :value="r.id"
          >{{ r.number }}</option></select></label>
          <label><input
            v-model="c.flag"
            type="checkbox"
          >合同已含，仅影响试算</label>
        </template>
      </template>
      <label v-if="note[op]">{{ note[op] }}<textarea
        v-model="c.note"
        :required="!(op==='subitem'&&c.backlog)"
      /></label>
      <div>
        <button type="submit">
          确认{{ names[op] }}
        </button> <button
          type="button"
          @click="emit('cancel')"
        >
          返回
        </button>
      </div>
    </fieldset>
  </form>
</template>
