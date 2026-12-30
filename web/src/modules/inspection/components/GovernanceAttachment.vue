<script setup lang="ts">
import { ref, watch } from "vue";
import { inspection } from "@/api/inspection";
import { useInspectionRead } from "../requests";

const props=defineProps<{id:string;caption:string;inline?:boolean}>();
const open=ref(false);
const file=useInspectionRead(
  ()=>props.inline||open.value?props.id:undefined,
  async(id,signal)=>{
    const data=await inspection.photo(id,signal);
    const image=["image/png","image/jpeg","image/webp"].includes(data.type);
    if(!data.size||(!image&&(props.inline||data.type!=="application/pdf")))
      throw new Error("无法读取该原件。");
    return {data,image};
  },
);
const url=ref<string>();
watch(file.data,(blob,_,onCleanup)=>{
  url.value=undefined;
  if(!blob)return;
  const link=URL.createObjectURL(blob.data);
  url.value=link;
  onCleanup(()=>URL.revokeObjectURL(link));
},{flush:"sync"});
</script>
<template>
  <figure>
    <figcaption>{{ caption }}</figcaption>
    <button
      v-if="!inline"
      type="button"
      @click="open=!open"
    >
      {{ open?"收起":"获取原件" }}
    </button>
    <span
      v-if="file.busy.value"
      role="status"
    >正在读取原件…</span>
    <span
      v-if="file.failure.value"
      role="alert"
    >{{ file.failure.value }}</span>
    <img
      v-if="url && file.data.value?.image"
      :src="url"
      :alt="caption"
    >
    <a
      v-else-if="url"
      :href="url"
      download="治理原件.pdf"
    >下载 PDF 原件</a>
  </figure>
</template>
<style scoped>
figure { margin:0; break-inside:avoid; }
img { display:block; max-width:100%; max-height:65mm; object-fit:contain; }
</style>
