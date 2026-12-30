<script setup lang="ts">
import { ref, watch } from "vue";
import { useAuthStore } from "@/app/stores/auth";
import { kb, read, type Models } from "./work";
const props = defineProps<{ equipmentId: string }>();
const auth = useAuthStore();
const drawings = ref<Models["ArchiveDrawingEdition"][]>([]);
const docs = ref<Models["Edition"][]>([]);
watch([() => props.equipmentId, () => auth.user], async (_, __, invalidate) => {
  let active = true;
  invalidate(() => { active = false; });
  docs.value = [];
  drawings.value = [];
  if (auth.can("knowledge:drawing:view")) {
    const files = await read<Models["ArchiveDrawingEdition"][]>(kb+"drawings/by-object?equipmentId="+encodeURIComponent(props.equipmentId)).catch(()=>[]);
    if (active) drawings.value = files;
  }
  const rows = await read<Models["Edition"][]>(kb + "documents?equipmentId=" + encodeURIComponent(props.equipmentId)).catch(() => []);
  if (active) docs.value = rows;
}, { immediate: true, deep: true });
</script>
<template>
  <section v-if="drawings.length">
    <h2>关联图纸</h2>
    <p
      v-for="file in drawings"
      :key="file.id"
    >
      <router-link :to="'/knowledge/drawings/'+file.id">
        {{ file.number }} · {{ file.title }} · {{ file.revision }} · {{ file.status }}
      </router-link>
    </p>
  </section>
  <section v-if="docs.length">
    <h2>关联规程与说明书</h2>
    <p
      v-for="doc in docs"
      :key="doc.id"
    >
      <router-link :to="'/knowledge/documents/' + doc.id">
        {{ doc.title }} · {{ doc.number }} 第 {{ doc.revision }} 版
      </router-link>
    </p>
  </section>
</template>
