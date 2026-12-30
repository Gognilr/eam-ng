<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from "vue";
import { useAuthStore } from "@/app/stores/auth";
import { get, stamp, type Model } from "./permit";
const auth=useAuthStore();
const board=ref<Model["PermitDeskView"]>(), energy=ref<Model["EnergyView"][]>();
const active=computed(()=>board.value?.rows?.filter(r=>!r.frozen&&r.status==="ACTIVE")??[]);
const removed=computed(()=>energy.value?.filter(v=>v.file?.plan?.kind==="INTERLOCK"&&v.file.removed&&!v.file.restored)??[]);
let timer:number|undefined, serial=0;
async function load(){
  const token=++serial;
  const [current,records]=await Promise.all([
    auth.can("permit:permit:view")?get<Model["PermitDeskView"]>("permits").catch(()=>undefined):undefined,
    auth.can("specialty:energy:view")?get<Model["EnergyView"][]>("specialty/energy").catch(()=>undefined):undefined,
  ]);
  if (token===serial) { board.value=current;energy.value=records; }
}
onMounted(()=>{void load(); timer=window.setInterval(load,60000);});
onUnmounted(()=>{++serial;window.clearInterval(timer);});
</script>
<template>
  <aside
    v-if="board || energy"
    aria-label="当班作业和联锁摘除"
  >
    <RouterLink
      v-if="board"
      to="/maint/permits"
    >
      当班许可 {{ active.length }} 项 · {{ stamp(board.asOf) }}
    </RouterLink>
    <RouterLink
      v-for="v in removed"
      :key="v.file?.id"
      :to="'/specialty/energy/'+v.file?.id"
    >
      摘除中 {{ v.file?.plan?.circuit }} · 计划恢复 {{ stamp(v.file?.plan?.due) }}
    </RouterLink>
  </aside>
</template>
<style scoped>
aside{display:flex;gap:16px;flex-wrap:wrap;padding:12px 0;border-bottom:1px solid #c6d5df}
a{color:#18527d;font-size:14px}
</style>
