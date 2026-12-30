<script setup lang="ts">
import { computed, reactive, ref, watch } from "vue";
import type { components } from "@/api/generated/schema";
import { rawRequest } from "@/api/client";
import { errorMessage } from "@/api/problem";
import { actions,word } from "./turnaround";

type S=components["schemas"];
const props=defineProps<{board:S["TurnaroundBoard"];detail:S["ProjectView"];op:string;busy:boolean}>();
const emit=defineEmits<{save:[S["TurnaroundInput"],string,File?];close:[]}>();
const op=props.op,d=props.board.data!,project=props.detail.file!;
const input=reactive<S["TurnaroundInput"]>({});
const items=project.items??[];
const selected=computed(()=>items.find(x=>x.id===input.item));
watch(()=>input.target,id=>{
  if(op==="link-order")input.item=d.issues?.find(i=>i.id===id)?.item;
});
const task=(id?:string)=>props.detail.orders?.find(t=>t.id===id);
const types:Record<string,string[]>={
  propose:["BACKLOG","INSPECTION","REFORM","WORKSHOP","MANUAL"],assess:["PASS","REJECT"],scope:["ADD","REMOVE"],
  "blind-update":["INSTALLED","WAIT_REMOVE","REMOVED","RETAINED"],issue:["QUALITY","SAFETY","PROGRESS","RESOURCE"],
  finding:["DESIGN","QUALITY","UNFINISHED"],resource:["STAFF","MACHINE","STOP","START"],
};
const targets=computed(()=>{
  if(["assess","scope","generate"].includes(op))return d.pool?.map(v=>({id:v.id,text:v.title+" · "+word(v.status)}));
  if(["blind-update","blind-confirm"].includes(op))return d.blinds?.map(v=>({id:v.id,text:v.spec?.code+" · "+word(v.state)}));
  if(["check","finding"].includes(op))return d.checks?.map(v=>({id:v.id,text:v.category+" · "+v.title}));
  if(["link-order","follow","resolve"].includes(op))return d.issues?.filter(v=>!v.closedBy&&(op!=="link-order"||!v.order)).map(v=>({id:v.id,text:v.task+" · "+v.due}));
  if(["confirm-asset","submit-asset","create-asset"].includes(op))return d.assets?.map(v=>({id:v.id,text:v.input?.name+" · "+v.input?.serialNo}));
  if(op==="evaluate-contractor")return project.contracts?.map(v=>({id:v.id,text:v.winner+" · "+v.number}));
  return undefined;
});
const needsItem=["requirements","daily","accept-item","evidence","issue","finding","link-order"].includes(op);
const textRequired=["assess","requirements","meeting","issue","follow","finding","resolve","link-order","check","daily","blind-update","blind-confirm","resource","decline","conclude","accept-item","trial","accept-project","archive","evaluate-contractor","evaluate"].includes(op);
const signed=["confirm-asset","archive","conclude"].includes(op);
const password=ref(""),file=ref<File>(),notice=ref(""),additional=ref(""),attrs=ref("{}"),csv=ref("");
const category=computed(()=>["finding","blind-update","issue"].includes(op)?"PHOTO":"PROJECT_DOC");
const upload=computed(()=>["document","finding","blind-update","issue","resolve","trial","accept-project","accept-item","evaluate"].includes(op)||op==="resource"&&["STOP","START"].includes(input.kind??""));
const equipment=Array.from(new Set([project.equipment,...items.map(x=>x.equipment),...(d.assets??[]).map(v=>v.equipment)].filter((id):id is string=>!!id)));
const asset=reactive<S["EquipmentCreateRequest"]>({classId:"",manufacturerId:"",name:"",modelId:"",useStatus:"",techStatus:"",specialEquipment:false,attrVersionId:"",attrs:{}});
const columns={code:"编号",location:"位置 ID",pipe:"管线号",specification:"规格",material:"材质",medium:"介质",temperature:"温度及单位",pressure:"压力及单位",installer:"加装人 ID",remover:"拆除人 ID"};
const blind=reactive<S["BlindSpec"]>({});
const entries=reactive<Record<string,string>>(op==="template"?{...props.board.template?.entries}:{});
const signers=reactive<Record<string,string>>({});
const chosen=ref<string[]>([]),backlog=ref<S["PmView"][]>([]);
const tasks=reactive<S["TaskPlan"][]>(items.map(v=>({...d.tasks?.find(t=>t.order===v.order),item:v.id,order:v.order})));
const edges=reactive<S["TaskDependency"][]>((d.edges??[]).map(e=>({...e})));
const checks=(project.settings?.requiredDocs??[]).filter(k=>k.startsWith("?")).map(k=>k.substring(1));
watch(()=>input.kind,async kind=>{
  if(op!=="propose")return;
  input.source=undefined;input.sourceVersion=undefined;input.title=undefined;input.equipment=undefined;notice.value="";
  if(kind==="BACKLOG")try{
    const result=await rawRequest<S["PmBoard"]>("/api/v1/pm/register/BACKLOG",{method:"GET",cache:"no-store"});
    backlog.value=(result.rows??[]).filter(v=>v.status==="PENDING");
  }catch(e){notice.value=errorMessage(e);}
});
function submit(){
  notice.value="";
  const body:S["TurnaroundInput"]={...input};
  if(op==="propose"&&body.kind==="BACKLOG"){
    body.selection=backlog.value.filter(v=>chosen.value.includes(v.id??"")).map(v=>({id:v.id,version:v.version}));
    if(!body.selection.length){notice.value="请选择待办。";return;}
  }
  if(op==="network"){body.tasks=tasks;body.edges=edges;}
  if(op==="blind-list"){
    const rows=csv.value.trim().split(/\r?\n/).map(v=>v.split("\t"));
    if(csv.value.trim()&&rows.some(row=>row.length!==Object.keys(columns).length)){notice.value="请逐行粘贴十列数据。";return;}
    body.blinds=csv.value.trim()?rows.map(row=>Object.fromEntries(Object.keys(columns).map((k,i)=>[k,row[i]?.trim()]))):[blind];
  }
  if(op==="requirements")body.requirements=additional.value.split(/[,，、 ]/).map(v=>v.trim()).filter(Boolean);
  if(op==="daily"||op==="accept-item"){
    body.order=selected.value?.order;body.sourceVersion=task(body.order)?.version;body.source=selected.value?.completion;
  }
  if(op==="template"||op==="start-review")body.sourceVersion=props.board.template?.version;
  if(op==="start-review")body.assignment=signers;
  if(["template","evaluate","checklist"].includes(op))body.responses=entries;
  if(op==="new-asset"){
    try{asset.attrs=JSON.parse(attrs.value);body.asset=asset;}catch{notice.value="技术参数应为对象格式。";return;}
  }
  emit("save",body,password.value,file.value);
  password.value="";
}
</script>

<template>
  <form
    class="ta-form"
    @submit.prevent="submit"
  >
    <h3>{{ actions[op] }} · 第 {{ board.version }} 版</h3>
    <fieldset :disabled="busy">
      <label v-if="types[op]">类别<select
        v-model="input.kind"
        required
      ><option
        v-for="k in types[op]"
        :key="k"
        :value="k"
      >{{ word(k) }}</option></select></label>
      <label v-if="targets">办理对象<select
        v-model="input.target"
        required
      ><option
        v-for="v in targets"
        :key="v.id"
        :value="v.id"
      >{{ v.text }}</option></select></label>
      <label v-if="needsItem">分项<select
        v-model="input.item"
        :required="!['issue','finding'].includes(op)"
      >
        <option
          v-for="v in items"
          :key="v.id"
          :value="v.id"
        >{{ v.title }}　{{ task(v.order)?.no }}</option></select></label>
      <template v-if="op==='propose'">
        <div v-if="input.kind==='BACKLOG'">
          <p>选中 {{ chosen.length }} 项</p>
          <label
            v-for="v in backlog"
            :key="v.id"
          ><input
            v-model="chosen"
            type="checkbox"
            :value="v.id"
          >{{ v.title }} · 第 {{ v.version }} 版</label>
        </div>
        <template v-else>
          <template v-if="input.kind==='MANUAL'||input.kind==='WORKSHOP'">
            <label>条目<input
              v-model.trim="input.title"
              required
            ></label><label>设备 ID<input
              v-model.trim="input.equipment"
              required
            ></label>
          </template>
          <template v-else>
            <label>原单 ID<input
              v-model.trim="input.source"
              required
            ></label><label>版本<input
              v-model.number="input.sourceVersion"
              type="number"
              min="0"
              required
            ></label>
          </template>
          <label v-if="input.kind!=='REFORM'">预估费用<input
            v-model.number="input.cost"
            type="number"
            min="0"
            step=".01"
            required
          ></label>
        </template>
      </template>
      <p v-if="op==='freeze'">
        将所有通过专业评审的条目冻结为基准。以后增减均需审批。
      </p>
      <p v-if="op==='apply-scope'">
        执行已批准的变更 · {{ d.decisions?.at(-1)?.reason }}
      </p>
      <label v-if="op==='generate'">规程修别编码（停机待办取原单）<input v-model.trim="input.code"></label>
      <template v-if="op==='network'">
        <table>
          <thead><tr><th>工单</th><th>子项</th><th>工期（天）</th><th>执行单位 ID</th><th>每日工时</th></tr></thead>
          <tbody>
            <tr
              v-for="t in tasks"
              :key="t.item"
            >
              <td>{{ task(t.order)?.no }}</td><td>
                <input
                  v-model="t.group"
                  required
                >
              </td>
              <td>
                <input
                  v-model.number="t.days"
                  type="number"
                  min="1"
                  required
                >
              </td><td>
                <input
                  v-model.trim="t.executor"
                  required
                >
              </td>
              <td>
                <input
                  v-model.number="t.hours"
                  type="number"
                  min="0.01"
                  step=".01"
                  required
                >
              </td>
            </tr>
          </tbody>
        </table>
        <div
          v-for="(e,i) in edges"
          :key="i"
        >
          <select
            v-model="e.from"
            aria-label="前置工单"
            required
          >
            <option
              v-for="t in tasks"
              :key="t.item"
              :value="t.order"
            >
              {{ task(t.order)?.no }}
            </option>
          </select>
          <select
            v-model="e.relation"
            aria-label="关系"
            required
          >
            <option value="FS">
              完成后开始
            </option><option value="SS">
              开始后开始
            </option>
          </select>
          <select
            v-model="e.to"
            aria-label="后继工单"
            required
          >
            <option
              v-for="t in tasks"
              :key="t.item"
              :value="t.order"
            >
              {{ task(t.order)?.no }}
            </option>
          </select>
          延迟天数 <input
            v-model.number="e.lag"
            aria-label="延迟天数"
            type="number"
            min="0"
            required
          >
          <button
            type="button"
            @click="edges.splice(i,1)"
          >
            移除关系
          </button>
        </div>
        <button
          type="button"
          @click="edges.push({relation:'FS',lag:0})"
        >
          添加先后关系
        </button>
      </template>
      <label v-if="op==='daily'">完成百分比<input
        v-model.number="input.percent"
        type="number"
        min="0"
        max="99"
        required
      ></label>
      <template v-if="op==='resource'">
        <label>数量<input
          v-model.number="input.cost"
          min=".01"
          type="number"
          step=".01"
          required
        ></label>
        <label>项目承包商<select v-model="input.source"><option
          v-for="v in project.contracts"
          :key="v.id"
          :value="v.company"
        >{{ v.winner }}</option></select></label>
      </template>
      <template v-if="op==='blind-list'">
        <label
          v-for="(title,k) in columns"
          :key="k"
        >{{ title }}<input
          v-model.trim="blind[k]"
          :required="!csv.trim()"
        ></label>
        <label>批量录入（按上方顺序粘贴表格，每行一块）<textarea v-model="csv" /></label>
      </template>
      <label v-if="['issue','resource','finding','document'].includes(op)">名称或任务<input
        v-model.trim="input.title"
        required
      ></label>
      <label v-if="['issue','finding','commander'].includes(op)">责任人账号 ID<input
        v-model.trim="input.person"
        required
      ></label>
      <label v-if="['issue','finding','accept-project'].includes(op)">{{ op==='accept-project'?'实际开始日':'整改期限' }}<input
        v-model="input.date"
        type="date"
        required
      ></label>
      <label v-if="['issue','finding'].includes(op)">整改措施<input
        v-model.trim="input.measure"
        required
      ></label>
      <label v-if="op==='finding'">分类<select
        v-model="input.before"
        required
      ><option :value="true">开车前必须整改</option><option :value="false">可以开车后整改</option></select></label>
      <p v-if="op==='link-order'">
        从分项读取设备与位置，生成独立的整改工单。原分项及开工条件保持不变。
      </p>
      <label v-if="op==='requirements'">适用专业类型编码（多个以逗号分开，无适用项须填写依据）<input v-model="additional"></label>
      <template v-if="op==='evidence'">
        <label>专业<select
          v-model="input.kind"
          required
        ><option
          v-for="k in d.requirements?.[input.item??'']"
          :key="k"
        >{{ k }}</option></select></label>
        <label>专业原件 ID<input
          v-model.trim="input.source"
          required
        ></label><label>版本<input
          v-model.number="input.sourceVersion"
          type="number"
          min="0"
          required
        ></label>
      </template>
      <template v-if="op==='template'||op==='start-review'">
        <label
          v-for="(v,k) in board.template?.entries"
          :key="k"
        >{{ k }}
          <textarea
            v-if="op==='template'"
            v-model="entries[k]"
            required
          />
          <template v-else>{{ v }}<input
            v-model.trim="signers[k]"
            placeholder="检查人账号 ID"
            required
          ></template>
        </label>
        <div v-if="op==='template'">
          <input
            v-model.trim="additional"
            placeholder="增加项目名称"
          ><button
            type="button"
            :disabled="!additional"
            @click="entries[additional]=''"
          >
            添加
          </button>
          <label
            v-for="k in Object.keys(entries).filter(v=>!(v in (board.template?.entries??{})))"
            :key="k"
          >{{ k }}<input
            v-model="entries[k]"
            required
          ></label>
        </div>
      </template>
      <template v-if="op==='checklist'">
        <p>逐项填写“适用”或“不适用，具体依据”。</p><label
          v-for="k in checks"
          :key="k"
        >{{ k }}<input
          v-model.trim="entries[k]"
          required
        ></label>
      </template>
      <label v-if="op==='document'">资料类别<select
        v-model="input.kind"
        required
      ><option
        v-for="k in d.required"
        :key="k"
      >{{ k }}</option></select></label>
      <label v-if="op==='document'||op==='retire'">设备<select
        v-model="input.equipment"
        required
      ><option
        v-for="k in equipment"
        :key="k"
        :value="k"
      >{{ d.assets?.find(v=>v.equipment===k)?.code??k }}</option></select></label>
      <template v-if="op==='new-asset'">
        <label>设备名称<input
          v-model="asset.name"
          required
        ></label><label>子类 ID<input
          v-model.trim="asset.classId"
          required
        ></label>
        <label>位号 ID<input
          v-model.trim="asset.locationId"
          required
        ></label><label>制造商 ID<input
          v-model.trim="asset.manufacturerId"
          required
        ></label>
        <label>型号 ID<input
          v-model.trim="asset.modelId"
          required
        ></label><label>出厂编号<input
          v-model.trim="asset.serialNo"
          required
        ></label>
        <label>使用状态编码<input
          v-model="asset.useStatus"
          required
        ></label><label>技术状态编码<input
          v-model="asset.techStatus"
          required
        ></label>
        <label><input
          v-model="asset.specialEquipment"
          type="checkbox"
        >特种设备</label>
        <template v-if="asset.specialEquipment">
          <label>种类编码<input
            v-model="asset.seKindCode"
            required
          ></label><label>目录编码<input
            v-model="asset.seCatalogCode"
            required
          ></label>
        </template>
        <label>参数模板版本 ID<input
          v-model.trim="asset.attrVersionId"
          required
        ></label><label>技术参数 JSON<textarea
          v-model="attrs"
          required
        /></label>
      </template>
      <label v-if="op==='retire'||op==='scope'">申请原因<input
        v-model.trim="input.reason"
        required
      ></label>
      <template v-if="op==='evaluate'">
        <label
          v-for="k in ['工期','费用','质量','安全','经验']"
          :key="k"
        >{{ k }}<textarea
          v-model.trim="entries[k]"
          required
        /></label>
      </template>
      <label v-if="textRequired">记录或依据<textarea
        v-model.trim="input.note"
        required
      /></label>
      <label v-if="upload">{{ category==='PHOTO'?'现场照片':'原件' }}<input
        type="file"
        :accept="category==='PHOTO'?'image/*':'application/pdf,image/jpeg,image/png'"
        :required="op!=='issue'"
        @change="file=($event.target as HTMLInputElement).files?.[0]"
      ></label>
      <label v-if="signed">本人重新认证并使用已登记手写签名<input
        v-model="password"
        type="password"
        autocomplete="off"
        required
      ></label>
      <p role="alert">
        {{ notice }}
      </p>
      <button type="submit">
        {{ actions[op] }}
      </button><button
        type="button"
        @click="emit('close')"
      >
        取消
      </button>
    </fieldset>
  </form>
</template>
<style scoped>
.ta-form fieldset{display:flex;gap:10px;flex-wrap:wrap;border:1px solid #b7c2ca}
.ta-form label{display:grid;gap:4px;max-width:100%}
.ta-form textarea{min-width:240px}
.ta-form input[type=number]{width:90px}
</style>
