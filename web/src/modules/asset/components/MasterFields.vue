<script setup lang="ts">
import {computed, onBeforeUnmount, ref, watch} from "vue";
import {client,unwrap} from "@/api/client";
import type {components} from "@/api/generated/schema";
import {useAuthStore} from "@/app/stores/auth";
import {techStates, unsealTargets, useStates} from "../presentation";
import {labels,record,type Draft} from "../master-application";
import LedgerTree from "./LedgerTree.vue";

const props=defineProps<{creating:boolean}>();
const form=defineModel<Draft>({required:true});
const auth=useAuthStore();
type S=components["schemas"];
const orgs=ref<S["OrgUnitView"][]>([]);
const dicts=ref<S["DictionaryTypeView"][]>([]);
const mode=ref(form.value.locationId?"position":"store");
const models=ref<S["EquipmentModelChoice"][]>([]);
const fields=ref<Record<string,unknown>[]>([]);
const message=ref("");
const tips=ref("");
const selecting=ref(props.creating&&!form.value.classId);
const loading=ref(false);
const abort=new AbortController();
const currentClass=ref("");
const editable=ref(false);
let loadId=0;
const basic=["serialNo","finAssetNo","designTagNo"] as const;
const counts=["dynamicSealCount","staticSealCount"] as const;
const dates=["manufactureDate","commissionDate"] as const;
const canReadClasses=computed(()=>auth.can("asset:class:view"));
const selectedModel=computed(()=>models.value.find(x=>x.modelId===form.value.modelId));
function codes(type:string){
  return dicts.value.find(x=>x.code===type)?.items?.filter(x=>x.enabled&&x.code)??[];
}
const catalog=computed(()=>codes("SE_CATALOG"));
const kinds=computed(()=>catalog.value.filter(x=>!x.parentCode));
const leaves=computed(()=>catalog.value.filter(x=>{
  if(!x.parentCode||catalog.value.some(child=>child.parentCode===x.code))return false;
  let parent=x.parentCode;
  for(let n=0;parent&&n<catalog.value.length;n++){
    if(parent===form.value.seKindCode)return true;
    parent=catalog.value.find(item=>item.code===parent)?.parentCode??"";
  }
  return false;
}));
async function choices(){
  if(props.creating&&auth.can("sys:org:view")){
    try{orgs.value=await unwrap(await client.GET("/api/v1/org/units",{params:{query:{includeDisabled:false}},signal:abort.signal}));}
    catch{tips.value="未能读取保管单位，请检查组织查看权限。";}
  }
  try{dicts.value=await unwrap(await client.GET("/api/v1/config/dicts",{signal:abort.signal}));}
  catch{tips.value+=" 字典不可用，请重新读取后再变更类别。";}
}
void choices();
async function choose(id?:string){
  if(!id||!canReadClasses.value)return;
  const seq=++loadId;
  loading.value=true;message.value="";
  try{
    const base=await unwrap(await client.GET("/api/v1/asset/classes/{id}",{params:{path:{id}},cache:"no-store",signal:abort.signal}));
    if(seq!==loadId)return;
    // hardcode-ok: 主数据标准第 5 节，设备引用三级子类。
    if(base.level!==3||!base.enabled){message.value="请展开至可用的设备子类。";return;}
    const spec=await unwrap(await client.GET("/api/v1/asset/equipment-applications/templates/{id}",{params:{path:{id}},cache:"no-store",signal:abort.signal}));
    if(seq!==loadId)return;
    if(!spec.versionId||!Array.isArray(spec.fields))throw new Error();
    // 父组件接收新草稿后才会回传 modelValue。新选子类直接按本次返回的版本开放填写。
    const changed=id!==form.value.classId;
    if(changed){
      form.value={...form.value,classId:id,manufacturerId:undefined,modelId:undefined,attrs:{},attrVersionId:spec.versionId};
    }
    editable.value=changed||spec.versionId===form.value.attrVersionId;
    fields.value=spec.fields.filter(record);
    models.value=spec.models??[];
    currentClass.value=base.name??base.code??"";
    selecting.value=false;
    if(!editable.value)message.value="原参数版本已变化，旧值保留。变更参数前请先核对模板版本。";
  }catch{if(seq===loadId)message.value="无法读取该分类的已发布模板和型号，请核对分类范围或模板。";}
  finally{if(seq===loadId)loading.value=false;}
}
void choose(form.value.classId);
function chooseModel(){
  form.value.manufacturerId=selectedModel.value?.manufacturerId;
}
watch(mode,()=>{form.value.locationId=null;form.value.custodianOrgId=null;});
onBeforeUnmount(()=>{loadId++;abort.abort();});
function attr(code:string,value:unknown){
  if(value===""||value==null)delete form.value.attrs[code];
  else form.value.attrs[code]=value;
}
function setValue(code:string,event:Event,numeric:boolean){
  const raw=(event.target as HTMLInputElement).value;
  attr(code,raw&&numeric?Number(raw):raw);
}
const isNumber=(type:unknown)=>["INTEGER","NUMBER","DECIMAL","INT"].includes(String(type));
const isFlag=(type:unknown)=>["BOOLEAN","BOOL"].includes(String(type));
const isReference=(type:unknown)=>String(type).startsWith("REF_")||type==="FILE";
defineExpose({loading});
</script>

<template>
  <p
    v-if="tips"
    role="status"
  >
    {{ tips }}
  </p>
  <fieldset>
    <legend>铭牌与分类</legend>
    <label>设备名称<input
      v-model.trim="form.name"
      required
      maxlength="100"
    ></label>
    <label
      v-for="key in basic"
      :key="key"
    >{{ labels[key] }}<input v-model.trim="form[key]"></label>
    <label
      v-for="key in dates"
      :key="key"
    >{{ labels[key] }}<input
      v-model="form[key]"
      type="date"
    ></label>
    <div class="wide">
      <p>设备分类　{{ currentClass|| (form.classId?"沿用原分类":"待选") }}</p>
      <el-button
        v-if="canReadClasses"
        :disabled="loading"
        @click="selecting=!selecting"
      >
        {{ selecting?"收起分类":"选择分类" }}
      </el-button>
      <span v-else> 需要分类查看权限才能选用新分类。</span>
      <LedgerTree
        v-if="selecting&&canReadClasses"
        kind="class"
        :selected="form.classId"
        @select="choose"
      />
      <p
        v-if="message"
        role="status"
      >
        {{ message }}
      </p>
    </div>
    <label class="wide">制造商及型号
      <select
        v-model="form.modelId"
        :disabled="loading||!models.length"
        @change="chooseModel"
      >
        <option
          v-if="!selectedModel"
          :value="form.modelId"
          disabled
        >{{ form.modelId?"沿用原制造商及型号":"先选择设备子类" }}</option>
        <option
          v-for="m in models"
          :key="m.modelId"
          :value="m.modelId"
        >{{ m.manufacturer }} · {{ m.modelNo }}</option>
      </select>
    </label>
    <label>资产类别<select v-model="form.assetCategoryCode">
      <option :value="null">未登记</option>
      <option
        v-if="form.assetCategoryCode&&!codes('ASSET_CATEGORY').some(x=>x.code===form.assetCategoryCode)"
        :value="form.assetCategoryCode"
      >{{ form.assetCategoryCode }}</option>
      <option
        v-for="x in codes('ASSET_CATEGORY')"
        :key="x.code"
        :value="x.code"
      >{{ x.name }}</option>
    </select></label>
    <label
      v-for="key in counts"
      :key="key"
    >{{ labels[key] }}<input
      v-model.number="form[key]"
      type="number"
      min="0"
      step="1"
    ></label>
    <label>特种设备<select
      v-model="form.specialEquipment"
      @change="form.seKindCode=null;form.seCatalogCode=null"
    >
      <option :value="false">否</option><option :value="true">是</option>
    </select></label>
    <template v-if="form.specialEquipment">
      <label>特种设备种类<select
        v-model="form.seKindCode"
        @change="form.seCatalogCode=null"
      >
        <option
          v-for="x in kinds"
          :key="x.code"
          :value="x.code"
        >{{ x.name }}</option>
      </select></label>
      <label>监管目录<select v-model="form.seCatalogCode">
        <option :value="null">未登记</option>
        <option
          v-for="x in leaves"
          :key="x.code"
          :value="x.code"
        >{{ x.name }}</option>
      </select></label>
    </template>
    <label class="wide">备注<textarea
      v-model="form.remark"
      maxlength="500"
    /></label>
  </fieldset>
  <fieldset v-if="creating">
    <legend>首次建账</legend>
    <label>使用状态<select v-model="form.useStatus"><option
      v-for="v in unsealTargets"
      :key="v"
      :value="v"
    >{{ useStates.get(v) }}</option></select></label>
    <label>技术状况<select v-model="form.techStatus"><option
      v-for="[code,text] in techStates"
      :key="code"
      :value="code"
    >{{ text }}</option></select></label>
    <label>放置方式<select v-model="mode"><option value="store">未安装，指定保管单位</option><option value="position">已安装，选择位号</option></select></label>
    <label v-if="mode==='store'">保管单位<select v-model="form.custodianOrgId"><option
      v-for="o in orgs"
      :key="o.id"
      :value="o.id"
    >{{ o.name }}</option></select></label>
    <LedgerTree
      v-else-if="auth.can('asset:location:view')"
      kind="location"
      :selected="form.locationId??undefined"
      @select="form.locationId=$event??null"
    />
    <span v-else>请选择有权查看的安装位置。</span>
  </fieldset>
  <fieldset v-if="editable&&fields.length">
    <legend>模板参数</legend>
    <label
      v-for="f in fields"
      :key="String(f.code)"
    >{{ f.name||f.code }}{{ f.required?"（必填）":"" }}
      <select
        v-if="isFlag(f.type)"
        :value="form.attrs[String(f.code)]"
        @change="attr(String(f.code), ($event.target as HTMLSelectElement).value===''?'':($event.target as HTMLSelectElement).value==='true')"
      >
        <option value="">未填</option><option value="true">是</option><option value="false">否</option>
      </select>
      <span v-else-if="isReference(f.type)">{{ form.attrs[String(f.code)]?"沿用已核对引用":"请通过专用引用或附件入口维护" }}</span>
      <input
        v-else
        :type="isNumber(f.type)?'number':f.type==='DATE'?'date':'text'"
        :value="form.attrs[String(f.code)]"
        @input="setValue(String(f.code),$event,isNumber(f.type))"
      >
    </label>
  </fieldset>
</template>

<style scoped>
fieldset { display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,235px),1fr));gap:12px;border:0;border-top:1px solid var(--el-border-color);margin:12px 0;padding:12px 0; }
legend { font-weight:600;padding-right:10px; }
label { display:grid;gap:4px;align-content:start;min-width:0; }
.wide { grid-column:1/-1; }
input,select,textarea { width:100%;min-height:34px;padding:6px;border:1px solid var(--el-border-color);border-radius:3px;background:var(--el-bg-color);color:inherit;box-sizing:border-box; }
</style>
