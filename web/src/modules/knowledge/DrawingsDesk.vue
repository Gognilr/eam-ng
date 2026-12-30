<script setup lang="ts">
import { onBeforeUnmount, onMounted, reactive, ref, watch } from "vue";
import { useRoute } from "vue-router";
import { kb, useWork, attach, read, write, firstFile, type Models } from "./work";
import "../report/report.css";
type Drawing = Models["ArchiveDrawingEdition"];
const {auth,busy,error,lost,run,current}=useWork();
const route=useRoute();
const url=kb+"drawings";
const equipment=ref(""),location=ref("");
const rows=ref<Drawing[]>([]),selected=ref<Drawing>();
const form=reactive({number:"",title:"",category:"PID",revision:"",equipment:"",location:"",note:""});
const dwg=ref<File>(),pdf=ref<File>(),manual=ref<File>();
const viewer=ref("");
function closePreview(){if(viewer.value) URL.revokeObjectURL(viewer.value);viewer.value="";}
onBeforeUnmount(closePreview);
watch(current,ok=>{if(!ok){closePreview();rows.value=[];selected.value=undefined;}});
async function preview(){
  const id=selected.value?.pdf;
  if(!id)return;
  closePreview();
  const reply=await fetch("/api/v1/file/files/"+id+"/content",{credentials:"same-origin",cache:"no-store"});
  if(!reply.ok||!reply.headers.get("content-type")?.startsWith("application/pdf")){
    selected.value=undefined;rows.value=[];throw new Error("当前无法读取该版 PDF，请刷新权限和文件状态。");
  }
  const data=await reply.blob();
  if(current()&&selected.value?.pdf===id)viewer.value=URL.createObjectURL(data);
}
const states:Record<string,string>={DRAFT:"草稿",PENDING_REVIEW:"待审核",EFFECTIVE:"生效",SUPERSEDED:"历史版"};
async function load(id?:string){
  closePreview();rows.value=[];selected.value=undefined;manual.value=undefined;
  const q=new URLSearchParams();
  if(equipment.value)q.set("equipmentId",equipment.value);
  if(location.value)q.set("locationId",location.value);
  const result=await read<Drawing[]>(url+"/by-object?"+q);
  const detail=id?await read<Drawing>(url+"/"+id):undefined;
  if(current()){rows.value=result;selected.value=detail;}
}
watch(()=>route.params.id, id=>run(()=>load(String(id||""))));
onMounted(()=>run(()=>load(String(route.params.id||""))));
async function add(){
  const drawing=await attach(dwg.value,"DRAWING_SOURCE");
  const preview=await attach(pdf.value,"DRAWING_SOURCE");
  if(!current())return;
  const saved=await write<Drawing>(url,{...form,operation:crypto.randomUUID(),location:form.location||undefined,dwg:drawing,pdf:preview});
  await load(saved.id);
}
async function step(action:string){
  const d=selected.value;if(!d)return;
  const extra=action==="supply-pdf"?await attach(manual.value,"DRAWING_SOURCE"):undefined;
  if(!current())return;
  await write(url+"/"+d.id+"/actions/"+action,{version:d.version,pdf:extra});
  await load(d.id);
}
</script>
<template>
  <main class="report-desk">
    <header>
      <h1>图纸与版本</h1><router-link to="/knowledge">
        资料库
      </router-link>
    </header>
    <p
      v-if="error"
      role="alert"
    >
      {{ error }}
    </p>
    <template v-if="current()&&!lost">
      <section>
        <form @submit.prevent="run(()=>load())">
          <label>设备编号（ID）<input v-model.trim="equipment"></label><label>位置编号（ID）<input v-model.trim="location"></label>
          <button :disabled="busy">
            按原关联查找
          </button>
        </form>
        <div class="scroll">
          <table>
            <thead><tr><th>图号 · 名称</th><th>位号</th><th>版次</th><th>状态</th><th>说明</th></tr></thead>
            <tbody>
              <tr
                v-for="row in rows"
                :key="row.id"
              >
                <td>
                  <button
                    :disabled="busy"
                    @click="run(()=>load(row.id))"
                  >
                    {{ row.number }} · {{ row.title }}
                  </button>
                </td>
                <td>{{ row.tag ?? "未绑定位置" }}</td><td>{{ row.revision }}</td><td>{{ states[row.status??""] }}</td><td>{{ row.note }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <p v-if="!rows.length&&!busy">
          未取得可查图纸。
        </p>
      </section>
      <section v-if="selected">
        <h2>{{ selected.title }} · {{ selected.revision }} · {{ states[selected.status??""] }}</h2>
        <p>{{ selected.preview }}　设备 {{ selected.equipment }}　位置 {{ selected.location??"未登记" }}</p>
        <div class="tools">
          <a :href="'/api/v1/file/files/'+selected.dwg+'/content'">下载本版 DWG 原图</a>
          <template v-if="selected.availableActions?.includes('supply-pdf')">
            <input
              type="file"
              accept=".pdf"
              aria-label="补传本版 PDF"
              @change="manual=firstFile($event)"
            >
            <button
              :disabled="busy||!manual"
              @click="run(()=>step('supply-pdf'))"
            >
              补传 PDF
            </button>
          </template>
          <button
            v-if="selected.availableActions?.includes('submit')"
            :disabled="busy"
            @click="run(()=>step('submit'))"
          >
            提交本版审核
          </button>
          <button
            v-if="auth.can('knowledge:drawing:edit')"
            @click="Object.assign(form,{number:selected.number,title:selected.title,equipment:selected.equipment,location:selected.location??'',revision:'',note:''})"
          >
            沿用图号与关联
          </button>
        </div>
        <button
          v-if="selected.pdf"
          :disabled="busy"
          @click="run(preview)"
        >
          在线查看本版 PDF
        </button>
        <object
          v-if="viewer"
          :key="viewer"
          class="media"
          type="application/pdf"
          :data="viewer"
        >
          <a :href="'/api/v1/file/files/'+selected.pdf+'/content'">打开本版 PDF</a>
        </object>
      </section>
      <section v-if="auth.can('knowledge:drawing:edit')">
        <h2>登记新版本</h2>
        <form @submit.prevent="run(add)">
          <label>图号<input
            v-model.trim="form.number"
            required
          ></label><label>名称<input
            v-model.trim="form.title"
            required
          ></label>
          <label>版次<input
            v-model.trim="form.revision"
            required
          ></label>
          <label>类别<select v-model="form.category"><option
            v-for="k in ['PID','LAYOUT','EQUIPMENT','ELECTRICAL','INSTRUMENT','PIPING_ISO','CIVIL','OTHER']"
            :key="k"
          >{{ k }}</option></select></label>
          <label>设备 ID<input
            v-model.trim="form.equipment"
            required
          ></label><label>位置 ID<input v-model.trim="form.location"></label>
          <label>修订说明<input
            v-model.trim="form.note"
            required
          ></label><label>DWG 原图<input
            type="file"
            accept=".dwg"
            required
            @change="dwg=firstFile($event)"
          ></label>
          <label>人工 PDF<input
            type="file"
            accept=".pdf"
            @change="pdf=firstFile($event)"
          ></label>
          <button :disabled="busy">
            保存草稿
          </button>
        </form>
      </section>
    </template>
  </main>
</template>
