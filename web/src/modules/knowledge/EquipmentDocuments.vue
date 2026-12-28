<script setup lang="ts">
import { ref, watch } from "vue";
import { useAuthStore } from "@/app/stores/auth";
import { kb, read, type Models } from "./work";
const props = defineProps<{ equipmentId: string }>();
const auth = useAuthStore();
const docs = ref<Models["Edition"][]>([]);
watch([() => props.equipmentId, () => auth.user], async (_, __, invalidate) => {
  let active = true;
  invalidate(() => { active = false; });
  docs.value = [];
  const rows = await read<Models["Edition"][]>(kb + "documents?equipmentId=" + encodeURIComponent(props.equipmentId)).catch(() => []);
  if (active) docs.value = rows;
}, { immediate: true, deep: true });
</script>
<template>
  <section v-if="docs.length">
    <h2>关联规程与说明书</h2>
    <p v-for="doc in docs" :key="doc.id">
      <router-link :to="'/knowledge/documents/' + doc.id">{{ doc.title }} · {{ doc.number }} 第 {{ doc.revision }} 版</router-link>
    </p>
  </section>
</template>
