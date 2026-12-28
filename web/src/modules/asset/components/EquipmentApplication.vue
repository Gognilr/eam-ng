<script setup lang="ts">
import {computed,onBeforeUnmount,ref,shallowRef,watch} from "vue";
import { useAuthStore } from "@/app/stores/auth";
import {client,unwrap} from "@/api/client";
import {readEquipmentBasics} from "@/api/equipment-basics";
import {ApiError,httpStatus} from "@/api/problem";
import {formatDateTime} from "@/utils/date-time";
import {buildInput,draftFor,summaryRows,type Application,type Archive,type Draft,type Input} from "../master-application";
import MasterFields from "./MasterFields.vue";

const props=defineProps<{equipment?:Archive}>();
const emit=defineEmits<{verified:[archive:Archive];updated:[]}>();
const auth=useAuthStore();
const target=computed(()=>props.equipment?.id);
const allowed=computed(()=>Boolean(auth.user?.id&&auth.can("asset:equipment:view")&&auth.can("asset:equipment:edit")&&
  (!props.equipment||target.value&&props.equipment.availableActions?.some(a=>a.code==="edit"))));
const open=ref(false),busy=ref(false),issue=ref(""),notice=ref("");
const stage=ref<"desk"|"form"|"check"|"original">("desk");
const title=computed(()=>({desk:"我的设备申请",form:base.value?"变更主档":"单笔新增设备",check:"核对本次办理",original:"核对原申请"})[stage.value]);
const rows=shallowRef<Application[]>([]);
const selected=shallowRef<Application>();
const available=ref<string[]>([]);
const draft=ref<Draft>({attrs:{}});
const base=shallowRef<Archive>();
const sent=shallowRef<Input>();
const fields=ref<InstanceType<typeof MasterFields>>();
const changes=shallowRef<ReturnType<typeof summaryRows>>([]);
const reason=ref("");
const previous=ref<string>();
const statusNames:Record<string,string>={PENDING:"待设备组核对",APPROVED:"已批准",RETURNED:"已退回",REJECTED:"已驳回",WITHDRAWN:"已撤回"};
let active:AbortController|undefined;
function clear(){
  base.value=undefined;selected.value=undefined;rows.value=[];draft.value={attrs:{}};
  reason.value="";previous.value=undefined;sent.value=undefined;available.value=[];changes.value=[];
}
function close(){active?.abort();active=undefined;busy.value=false;open.value=false;issue.value="";clear();}
watch([()=>auth.user?.id,target,allowed,()=>props.equipment?.version],()=>{close();notice.value="";});
onBeforeUnmount(close);
async function run(job:(signal:AbortSignal)=>Promise<void>,writing=false){
  if(busy.value||!allowed.value)return;
  const controller=new AbortController();
  active=controller;busy.value=true;issue.value="";
  try{await job(controller.signal);}
  catch(error){
    if(active!==controller)return;
    if(error instanceof ApiError&&(error.status===httpStatus.forbidden||error.status===httpStatus.notFound)){
      clear();stage.value="desk";issue.value="记录不可用或权限已变化，请重新读取。";
    }else if(writing){
      clear();stage.value="desk";
      issue.value=error instanceof ApiError?error.message+" 请刷新申请和设备档案，核对前不要重复提交。":"未收到完整回执，请先刷新申请和档案核对结果。";
    }else issue.value=error instanceof Error?error.message:"未能核对数据，请重新读取。";
  }finally{if(active===controller){busy.value=false;active=undefined;}}
}
function desk(){
  if(busy.value)return;
  open.value=true;stage.value="desk";clear();
  return run(async signal=>{
    const result=await unwrap(await client.GET("/api/v1/asset/equipment-applications",{cache:"no-store",signal}));
    if(signal.aborted)return;
    rows.value=result.applications??[];
    available.value=result.availableActions??[];
  });
}
function edit(id?:string,original?:Application){
  if(busy.value)return;
  open.value=true;stage.value="form";clear();
  return run(async signal=>{
    const current=id?await readEquipmentBasics(id,signal):undefined;
    if(signal.aborted)return;
    if(id&&(current?.id!==id||!current?.availableActions?.some(a=>a.code==="edit")))throw new Error("当前档案不可编辑。");
    if(original&&!original.requestBody)throw new Error("原申请数据不完整。");
    draft.value=draftFor(current,original?.requestBody);
    base.value=current;
    reason.value=original?.reason??"";
    previous.value=original?.id;
    available.value=["preview"];
  });
}
function preview(){
  return run(async signal=>{
    const input=buildInput(base.value,draft.value,reason.value,previous.value);
    const result=await unwrap(await client.POST("/api/v1/asset/equipment-applications/actions/preview",{body:input,signal}));
    if(signal.aborted)return;
    const list=summaryRows(result.changes);
    if(!list.length)throw new Error("未取得可办理的变更摘要。");
    if(result.availableActions?.includes("submit")&&!input.reason)throw new Error("请填写本次申请原因。");
    changes.value=list;sent.value=input;available.value=result.availableActions??[];stage.value="check";
  });
}
function review(row:Application){
  selected.value=row;changes.value=summaryRows(row.changes);reason.value=row.reason??"";
  available.value=row.availableActions??[];stage.value="original";
}
function withdraw(){
  const id=selected.value?.id;
  if(!id||!available.value.includes("withdraw")||!window.confirm("确认撤回本人未办理的申请并保留原件？"))return;
  return run(async signal=>{
    const result=await unwrap(await client.POST("/api/v1/asset/equipment-applications/{id}/actions/withdraw",{params:{path:{id}},signal}));
    if(signal.aborted)return;
    if(!result.applications?.some(item=>item.id===id&&item.result==="WITHDRAWN"))throw new Error("请重新核对申请状态");
    clear();stage.value="desk";rows.value=result.applications;available.value=result.availableActions??[];
    notice.value="申请已撤回，台账未修改。";
  },true);
}
function commit(action:"submit"|"save"|"apply"){
  if(!available.value.includes(action))return;
  return run(async signal=>{
    const input=sent.value;
    if(action==="submit"&&input){
      const id=await unwrap(await client.POST("/api/v1/asset/equipment-applications/actions/submit",{body:input,signal}));
      if(signal.aborted)return;
      if(!id)throw new Error();
      close();notice.value="申请已提交，待设备组核对。请在设备台账的“我的设备申请”中查看，批准后由本人办理。";return;
    }
    const receipt=action==="apply"&&selected.value?.id?
      await unwrap(await client.POST("/api/v1/asset/equipment-applications/{id}/actions/apply",{params:{path:{id:selected.value.id}},signal})):
      action==="save"&&input?.equipmentId&&input.update?await unwrap(await client.PUT("/api/v1/asset/equipments/{id}",{params:{path:{id:input.equipmentId}},body:input.update,signal})):undefined;
    if(signal.aborted)return;
    const expected=action==="apply"?selected.value?.equipmentId:input?.equipmentId;
    if(!receipt?.equipmentId||(expected&&receipt.equipmentId!==expected))throw new Error();
    const current=await readEquipmentBasics(receipt.equipmentId,signal);
    if(signal.aborted)return;
    if(current.id!==receipt.equipmentId||current.version!==receipt.version)throw new Error();
    close();notice.value="已办理并核对档案 "+current.equipCode+"，版本 "+current.version;
    if(target.value===current.id)emit("verified",current);
    emit("updated");
  },true);
}
</script>
<template>
  <div
    v-if="allowed"
    class="master-entry"
  >
    <el-button
      v-if="equipment"
      data-master-edit
      @click="edit(target)"
    >
      变更主档
    </el-button>
    <el-button
      v-else
      data-master-desk
      @click="desk"
    >
      我的设备申请
    </el-button>
    <p
      v-if="notice"
      role="status"
    >
      {{ notice }}
    </p>
    <el-dialog
      :model-value="open"
      :title="title"
      width="min(780px,95vw)"
      append-to-body
      destroy-on-close
      :close-on-click-modal="false"
      :show-close="!busy"
      :close-on-press-escape="!busy"
      @update:model-value="(v:boolean)=>{if(!v)close();}"
    >
      <p
        v-if="issue"
        role="alert"
      >
        {{ issue }}
      </p>
      <p
        v-if="busy"
        role="status"
      >
        正在核对，请稍候…
      </p>
      <template v-if="stage==='desk'">
        <el-button
          v-if="available.includes('create')"
          type="primary"
          @click="edit()"
        >
          单笔新增设备
        </el-button>
        <el-button
          :disabled="busy"
          @click="desk"
        >
          刷新申请
        </el-button>
        <p>仅列出当前有权查看、尚未办理的单笔申请。原件过期或权限发生变化时，请回到档案重新核对。</p>
        <p v-if="!busy&&!issue&&!rows.length">
          暂无待办申请。
        </p>
        <article
          v-for="row in rows"
          :key="row.id"
          class="master-row"
        >
          <div>
            <strong>{{ row.name }}</strong> · {{ row.equipmentId?"资料变更":"新增" }} · {{ statusNames[row.result??""]??"请刷新" }}
            <p>{{ formatDateTime(row.submittedAt) }}　{{ row.reason }}</p>
          </div>
          <el-button
            :disabled="busy"
            @click="review(row)"
          >
            查看申请
          </el-button>
        </article>
      </template>
      <template v-else-if="stage==='form'&&available.includes('preview')">
        <fieldset
          class="edit"
          :disabled="busy"
        >
          <MasterFields
            ref="fields"
            v-model="draft"
            :creating="!base"
          />
          <label>申请原因（送审必填）<textarea
            v-model.trim="reason"
            maxlength="500"
          /></label>
        </fieldset>
      </template>
      <template v-else-if="stage==='check'||stage==='original'">
        <p v-if="selected">
          申请编号　{{ selected.id }} · {{ statusNames[selected.result??""] }}
        </p>
        <p>申请原因　{{ reason||"普通维护" }}</p>
        <table>
          <thead><tr><th>字段</th><th>原值</th><th>申请值</th></tr></thead>
          <tbody>
            <tr
              v-for="row in changes"
              :key="row.label"
            >
              <th scope="row">
                {{ row.label }}
              </th><td>{{ row.before }}</td><td>{{ row.after }}</td>
            </tr>
          </tbody>
        </table>
        <p v-if="available.includes('submit')">
          本次先送设备组确认，正式档案暂不变更。
        </p>
        <p v-if="available.includes('apply')">
          将按已批准内容办理一次。若档案已变化，请重新申请。
        </p>
      </template>
      <template #footer>
        <el-button
          :disabled="busy"
          @click="close"
        >
          关闭
        </el-button>
        <el-button
          v-if="stage==='original'||(stage==='form'&&!equipment)"
          :disabled="busy"
          @click="desk"
        >
          返回申请
        </el-button>
        <el-button
          v-if="stage==='check'"
          :disabled="busy"
          @click="available=['preview'];stage='form'"
        >
          返回修改
        </el-button>
        <el-button
          v-if="available.includes('preview')"
          type="primary"
          :disabled="busy||fields?.loading"
          @click="preview"
        >
          核对变更
        </el-button>
        <el-button
          v-if="stage==='check'&&available.includes('submit')"
          type="primary"
          :disabled="busy"
          @click="commit('submit')"
        >
          提交设备组确认
        </el-button>
        <el-button
          v-if="stage==='check'&&available.includes('save')"
          type="primary"
          :disabled="busy"
          @click="commit('save')"
        >
          保存普通修改
        </el-button>
        <el-button
          v-if="selected&&available.includes('revise')"
          type="primary"
          :disabled="busy"
          @click="edit(selected.equipmentId,selected)"
        >
          修改后重提
        </el-button>
        <el-button
          v-if="selected&&available.includes('withdraw')"
          :disabled="busy"
          @click="withdraw"
        >
          撤回申请
        </el-button>
        <el-button
          v-if="selected&&available.includes('apply')"
          type="primary"
          :disabled="busy"
          @click="commit('apply')"
        >
          按批准内容办理
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>
<style scoped>
.edit{border:0;margin:0;padding:0}
.master-row{display:flex;align-items:center;justify-content:space-between;gap:12px;padding:12px 0;border-bottom:1px solid var(--el-border-color);overflow-wrap:anywhere}
textarea,table{width:100%;box-sizing:border-box}
table{border-collapse:collapse;table-layout:fixed}
td,th{padding:8px;text-align:left;overflow-wrap:anywhere;border-bottom:1px solid var(--el-border-color)}
</style>
