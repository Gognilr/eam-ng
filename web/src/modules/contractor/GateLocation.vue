<script setup lang="ts">
import { onMounted, ref } from "vue";
import { read, useWork, type Models } from "../knowledge/work";
const { busy, run, error } = useWork();
const nodes = ref<Models["LocationRef"][]>([]);
const path = ref<Models["LocationRef"][]>([]);
const emit = defineEmits<{ pick: [location: Models["LocationRef"]] }>();
function open(route: Models["LocationRef"][]) {
  void run(async () => {
    const id = route[route.length - 1]?.id;
    const rows = await read<Models["LocationRef"][]>("/api/v1/asset/locations/tree" + (id ? "?parentId=" + id : ""));
    nodes.value = rows;
    path.value = route;
  });
}
onMounted(() => open([]));
</script>
<template>
  <fieldset :disabled="busy">
    <legend>从位置树选择</legend>
    <button
      type="button"
      @click="open([])"
    >
      厂区
    </button>
    <button
      v-for="(p,i) of path"
      :key="p.id"
      type="button"
      @click="open(path.slice(0,i+1))"
    >
      {{ p.name }}
    </button>
    <p
      v-if="error"
      role="alert"
    >
      {{ error }}
    </p>
    <div
      v-for="n of nodes"
      :key="n.id"
    >
      <button
        type="button"
        @click="emit('pick',n)"
      >
        选择 {{ n.name }} · {{ n.code }}
      </button>
      <button
        type="button"
        @click="open([...path,n])"
      >
        下级
      </button>
    </div>
    <small v-if="!nodes.length && !busy">无可选下级位置</small>
  </fieldset>
</template>
