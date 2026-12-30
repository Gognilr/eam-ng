<script setup lang="ts">
import { onMounted, reactive, ref } from "vue";
import { submissionCommand } from "@/api/client";
import { read, write, useWork, type Models } from "../knowledge/work";
import "./report.css";
const {run,busy,lost,current,error,message}=useWork();
const api="/api/v1/submission/";
const config=ref<Models["LocalSubmissionDesk"]>(),log=ref<Models["LocalSubmissionLog"]>();
const preview=ref<Models["LocalPreviewRow"][]>([]);
const source=ref("");
const channel=reactive({code:"",name:"",enabled:false,fault:false,version:0});
const mapping=reactive({channel:"",kind:"HAZARD",trigger:"MANUAL",minutes:1,enabled:false,version:0});
type Field=Models["SubmissionField"];
const fields=ref<Field[]>([{target:"number",source:["docNo"]},{target:"state",source:["status"]}]);
const kinds:Record<string,string>={HAZARD:"隐患",RISK:"风险措施",RISK_CHECK:"措施排查"};
const triggers:Record<string,string>={MANUAL:"手工",SCHEDULE:"定时",EVENT:"重大隐患确认"};
const labels:Record<string,string>={retry:"重试",hold:"挂起",release:"恢复",ACKED:"模拟已回执",FAILED:"失败",HOLD:"待处理",OK:"成功",PARTIAL:"部分失败"};
async function refresh(){
  preview.value=[];config.value=undefined;log.value=undefined;
  const desk=await read<Models["LocalSubmissionDesk"]>(api+"channels");
  const result=await read<Models["LocalSubmissionLog"]>(api+"records");
  if(current()){config.value=desk;log.value=result;}
}
function editRoute(c?:Models["LocalLocalChannel"]){
  Object.assign(channel,{code:c?.code??"",name:c?.name??"",enabled:!!c?.enabled,fault:!!c?.fault,version:c?.version??0});
}
function editRule(m?:Models["LocalLocalMapping"]){
  Object.assign(mapping,{channel:m?.channel??"",kind:m?.kind??"HAZARD",trigger:m?.trigger??"MANUAL",minutes:m?.minutes??1,enabled:!!m?.enabled,version:m?.version??0});
  fields.value=m?.fields?.map(v=>({...v}))??[{target:"number",source:["docNo"]}];
}
async function saveRoute(){const c=await write<Models["LocalLocalChannel"]>(api+"channels",channel);editRoute(c);await refresh();}
async function saveRule(){const m=await write<Models["LocalLocalMapping"]>(api+"mappings",{...mapping,fields:fields.value.map(f=>({
  ...f,constant:f.source?.length?undefined:f.constant,join:(f.source?.length??0)>1?f.join:undefined,
  format:f.source?.length===1&&f.source?.[0]?.endsWith("At")?f.format:undefined,codes:f.source?.length===1?f.codes:undefined,
}))});editRule(m);await refresh();}
async function submit(m:Models["LocalLocalMapping"],test:boolean){
  const url=api+"mappings/"+m.id+"/actions/";
  const input={source:source.value||undefined,version:m.version};
  preview.value=[];
  if(test)preview.value=await write(url+"preview",input);
  else {await submissionCommand(url+"run",input);await refresh();}
}
async function action(r:Models["LocalLocalReceipt"],key:string){
  await submissionCommand(api+"records/"+r.id+"/actions/"+key+"?version="+r.version);await refresh();
}
function dictionary(v:Field,event:Event){
  const text=(event.target as HTMLInputElement).value.trim();
  v.codes=text?Object.fromEntries(text.split(",").map(s=>s.split("="))):undefined;
}
onMounted(()=>run(refresh));
</script>
<template>
  <main class="report-desk">
    <header>
      <h1>数据上报 · 本机模拟</h1><button
        :disabled="busy"
        @click="run(refresh)"
      >
        刷新回执
      </button>
      <span v-if="config">{{ config.enabled?"模块已启用":"模块已停用，保留水位与回执" }}</span>
    </header>
    <small>仅在厂内进程中模拟 HTTP_JSON。未设置外部平台地址，不产生网络请求。</small>
    <p
      v-if="error"
      role="alert"
    >
      {{ error }}
    </p><p v-if="message">
      {{ message }}
    </p>
    <template v-if="current()&&!lost&&config">
      <template v-if="config.availableActions?.includes('configure')">
        <section>
          <header>
            <h2>模拟通道</h2><button @click="editRoute()">
              新建
            </button>
            <button
              v-for="c in config.channels"
              :key="c.id"
              @click="editRoute(c)"
            >
              {{ c.name }} · {{ c.enabled?"开启":"停用" }} {{ c.fault?"故障":"" }}
            </button>
          </header>
          <form @submit.prevent="run(saveRoute)">
            <label>通道编码<input
              v-model.trim="channel.code"
              :readonly="!!channel.version"
              required
              pattern="[A-Z][A-Z0-9_]{0,39}"
            ></label><label>名称<input
              v-model.trim="channel.name"
              required
            ></label>
            <label><input
              v-model="channel.enabled"
              type="checkbox"
            >开启</label><label><input
              v-model="channel.fault"
              type="checkbox"
            >模拟故障</label><button :disabled="busy">
              保存通道
            </button>
          </form>
        </section>
        <section>
          <header>
            <h2>字段映射</h2><button @click="editRule()">
              新建
            </button>
          </header>
          <div class="tools">
            <label>通道<select
              v-model="mapping.channel"
              :disabled="!!mapping.version"
            ><option
              v-for="c in config.channels"
              :key="c.id"
              :value="c.id"
            >{{ c.name }}</option></select></label>
            <label>来源<select
              v-model="mapping.kind"
              :disabled="!!mapping.version"
            ><option
              v-for="(v,k) in kinds"
              :key="k"
              :value="k"
            >{{ v }}</option></select></label>
            <label>触发<select
              v-model="mapping.trigger"
              :disabled="!!mapping.version"
            ><option
              v-for="(v,k) in triggers"
              :key="k"
              :value="k"
            >{{ v }}</option></select></label>
            <label v-if="mapping.trigger==='SCHEDULE'">间隔分钟<input
              v-model.number="mapping.minutes"
              type="number"
              min="1"
            ></label>
            <label><input
              v-model="mapping.enabled"
              type="checkbox"
            >启用映射</label>
          </div>
          <div
            v-for="(f,i) in fields"
            :key="i"
            class="tools"
          >
            <label>目标字段<input v-model.trim="f.target"></label>
            <label>来源（可多选）<select
              v-model="f.source"
              multiple
            ><option
              v-for="k in ['docNo','levelCode','status','reportedAt','updatedAt','version']"
              :key="k"
            >{{ k }}</option></select></label>
            <label v-if="!f.source?.length">常量<input v-model="f.constant"></label>
            <label v-if="(f.source?.length??0)>1">拼接符<input v-model="f.join"></label>
            <label v-if="f.source?.length===1">编码转换<input
              placeholder="MAJOR=4,TEAM=1"
              :value="Object.entries(f.codes??{}).map(p=>p.join('=')).join(',')"
              @change="dictionary(f,$event)"
            ></label>
            <label v-if="f.source?.[0]?.endsWith('At')">日期格式<select v-model="f.format"><option :value="undefined">原值</option><option>yyyy-MM-dd HH:mm:ss</option><option>yyyy-MM-dd</option><option>yyyyMMdd</option></select></label>
            <button @click="fields.splice(i,1)">
              移除
            </button>
          </div>
          <div class="tools">
            <button @click="fields.push({target:'',source:[]})">
              添加字段
            </button>
            <button
              :disabled="busy||!mapping.channel"
              @click="run(saveRule)"
            >
              保存映射
            </button>
          </div>
        </section>
        <section>
          <label>原件 ID（留空取有权范围）<input
            v-model.trim="source"
            @input="preview=[]"
          ></label>
          <div
            v-for="m in config.mappings"
            :key="m.id"
            class="tools"
          >
            <button @click="editRule(m)">
              {{ kinds[m.kind??''] }} · {{ triggers[m.trigger??''] }} · v{{ m.version }}
            </button>
            <span>{{ m.enabled?"开启":"关闭" }} · 水位 {{ m.watermark??"未推进" }}</span>
            <button
              v-if="m.availableActions?.includes('preview')"
              :disabled="busy||!config.enabled"
              @click="run(()=>submit(m,true))"
            >
              预览
            </button>
            <button
              v-if="m.availableActions?.includes('run')"
              :disabled="busy||!config.enabled"
              @click="run(()=>submit(m,false),'已处理，请核对回执。相同内容不重复提交。')"
            >
              本机模拟
            </button>
          </div>
          <p
            v-for="row in preview"
            :key="row.source"
          >
            {{ row.source }} · {{ row.values }}
          </p>
        </section>
      </template>
      <section>
        <h2>来源回执</h2>
        <div
          v-for="r in log?.receipts"
          :key="r.id"
          class="tools"
        >
          <span>{{ r.source }} · {{ labels[r.status??''] }} · 尝试 {{ r.attempts }} 次</span>
          <span>{{ r.receipt }} {{ r.error }} {{ r.retryAt }}</span>
          <button
            v-for="key in r.availableActions"
            :key="key"
            :disabled="busy"
            @click="run(()=>action(r,key))"
          >
            {{ labels[key] }}
          </button>
        </div><small v-if="!log?.receipts?.length">没有可读回执。</small>
      </section>
      <section>
        <h2>批次</h2>
        <p
          v-for="job in log?.jobs"
          :key="job.id"
        >
          {{ job.created }} · {{ job.id }} · {{ labels[job.status??''] }} · 成功 {{ job.success }} · 失败 {{ job.failed }} · 水位 {{ job.watermark??"未推进" }}
        </p>
      </section>
    </template>
  </main>
</template>
