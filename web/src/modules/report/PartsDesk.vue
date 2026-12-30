<script setup lang="ts">
import { computed, ref, onMounted } from "vue";
import { attach, firstFile, read, useWork, write, type Models } from "../knowledge/work";
import "./report.css";
const {run,lost,busy,current,error}=useWork();
const path="/api/v1/spare/items";
const rows=ref<Models["ArchiveCatalogPart"][]>([]),search=ref(""),id=ref(""),target=ref(""),mutual=ref(false),photo=ref<File>();
const options=computed(()=>rows.value.filter(r=>[r.item?.storeName,r.item?.code,r.item?.name].join(" ").includes(search.value)));
const part=computed(()=>rows.value.find(r=>r.item?.itemId===id.value));
const name=(key?:string)=>rows.value.find(r=>r.item?.itemId===key)?.item?.name;
async function load(){
  rows.value=[];target.value="";photo.value=undefined;
  const result=await read<Models["ArchiveCatalogPart"][]>(path);
  if(current())rows.value=result;
}
function pick(key?:string){id.value=key??"";target.value="";photo.value=undefined;}
async function change(action:string,other?:string,link?:string){
  const item=id.value;
  const file=action==="photo"?await attach(photo.value,"SPARE_IMAGE"):undefined;
  if(!current()||item!==id.value)return;
  await write(path+"/"+item+"/actions/"+action,{operation:link??crypto.randomUUID(),target:other,mutual:mutual.value,photo:file});
  await load();
}
onMounted(()=>run(load));
</script>
<template>
  <main class="report-desk">
    <header>
      <h1>备件目录</h1><button
        :disabled="busy"
        @click="run(load)"
      >
        刷新
      </button>
    </header>
    <p
      v-if="error"
      role="alert"
    >
      {{ error }}
    </p>
    <div
      v-if="current()&&!lost"
      class="cols"
    >
      <section>
        <label>查找机旁库、编码或备件<input v-model.trim="search"></label>
        <div class="scroll">
          <table>
            <thead><tr><th>机旁库</th><th>备件</th><th>当前数量</th><th>变动时间</th></tr></thead>
            <tbody>
              <tr
                v-for="r in options"
                :key="r.item?.itemId"
              >
                <td>{{ r.item?.storeName }}</td>
                <td>
                  <button
                    :disabled="busy"
                    :aria-pressed="r.item?.itemId===id"
                    @click="pick(r.item?.itemId)"
                  >
                    {{ r.item?.code }} {{ r.item?.name }}
                  </button>
                </td>
                <td>{{ r.item?.quantity }} {{ r.item?.unit }}</td><td>{{ r.item?.changedAt }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <small>外部仓储和在途数据未提供。替代关系不改变已安装记录、领用凭据或余额。</small>
      </section>
      <section
        v-if="part"
        :key="id"
      >
        <h2>{{ part.item?.name }} · 替代件</h2>
        <div
          v-for="r in part.substitutes"
          :key="r.id"
          class="tools"
        >
          <span>{{ name(r.item) }} · {{ r.mutual?"可互换":"单向替代" }}</span>
          <button
            v-if="r.outgoing&&part.availableActions?.includes('disable')"
            :disabled="busy"
            @click="run(()=>change('disable',r.item,r.id))"
          >
            停用关系
          </button>
        </div>
        <form
          v-if="part.availableActions?.includes('substitute')"
          @submit.prevent="run(()=>change('substitute',target))"
        >
          <label>可替代备件<select
            v-model="target"
            required
          ><option value="">请选择</option>
            <option
              v-for="r in rows.filter(row=>row.item?.itemId!==id)"
              :key="r.item?.itemId"
              :value="r.item?.itemId"
            >{{ r.item?.storeName }} · {{ r.item?.name }}</option>
          </select></label>
          <label><input
            v-model="mutual"
            type="checkbox"
          >双向互换</label><button :disabled="busy">
            登记关系
          </button>
        </form>
        <h2>备件图片</h2>
        <div class="tools">
          <a
            v-for="f in part.photos"
            :key="f"
            :href="'/api/v1/file/files/'+f+'/content'"
          ><img
            :src="'/api/v1/file/files/'+f+'/content'"
            :alt="part.item?.name"
            width="160"
          ></a>
        </div>
        <form
          v-if="part.availableActions?.includes('photo')"
          @submit.prevent="run(()=>change('photo'))"
        >
          <input
            type="file"
            aria-label="选择图片"
            accept="image/png,image/jpeg"
            @change="photo=firstFile($event)"
          ><button :disabled="busy||!photo">
            添加图片
          </button>
        </form>
      </section>
    </div>
  </main>
</template>
