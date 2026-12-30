<script setup lang="ts">
import { ref, watch } from "vue";
import { useRoute } from "vue-router";
import { useAuthStore } from "@/app/stores/auth";
import { flattenMenuTree } from "@/app/router";
import LibraryDesk from "./LibraryDesk.vue";
import AdmissionDesk from "../contractor/AdmissionDesk.vue";
import AppointmentDesk from "./AppointmentDesk.vue";
import "../inspection/inspection.css";
const auth = useAuthStore();
const route = useRoute();
const epoch = ref(0);
watch(() => auth.user, () => epoch.value++, { deep: true, flush: "sync" });
</script>
<template>
  <main
    v-if="auth.user?.id && flattenMenuTree(auth.user.menus).some(m => m.routePath === route.meta.menuPath)"
    :key="epoch + route.fullPath"
    class="inspection learning"
  >
    <LibraryDesk v-if="route.meta.menuPath === '/knowledge'" />
    <AppointmentDesk v-else-if="route.meta.menuPath === '/org/appointments'" />
    <AdmissionDesk v-else />
  </main>
  <p
    v-else
    role="alert"
  >
    菜单权限已变更，请刷新后重试。
  </p>
</template>
<style>
.learning fieldset { min-width: 0; margin: 0; padding: 0; border: none; }
.learning button, .learning input, .learning select, .learning textarea {
  padding: 7px 10px; color: inherit; font: inherit; border: 1px solid var(--c-line); border-radius: 3px; background: var(--c-surface); max-width: 100%;
}
.learning button { cursor: pointer; }
.learning button:disabled { opacity: .55; cursor: default; }
.learning button[aria-pressed=true], .learning button:hover:enabled { border-color: currentColor; font-weight: 600; }
.learning h1 { font-size: 21px; margin: 0; }
.learning h2 { font-size: 17px; }
.learning pre { font: inherit; white-space: pre-wrap; overflow-wrap: anywhere; margin: 0; line-height: 1.8; }
.learning [role=alert] { color: var(--c-danger, #ae2929); }
.learning .row { display: flex; flex-wrap: wrap; align-items: center; gap: 8px 16px; border-bottom: 1px solid var(--c-line); padding-block: 10px; overflow-wrap: anywhere; }
.learning .row > :first-child { flex: 1; }
.learning input[type=checkbox] { width: auto; }
.learning .inspection-panel { align-content: start; }
</style>
