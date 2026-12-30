<script setup lang="ts">
import { computed, provide, ref, watch } from "vue";
import { useRoute } from "vue-router";
import { flattenMenuTree } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";
import { inspectionAccessLost } from "../inspection/requests";
import "../inspection/inspection.css";
import FailureCases from "./FailureCases.vue";
import FailureSettings from "./FailureSettings.vue";
import RepairForm from "./RepairForm.vue";
import RepairList from "./RepairList.vue";
import RepairDetail from "./RepairDetail.vue";

const route = useRoute();
const auth = useAuthStore();
const lost = ref(false);
const epoch = ref(0);
const settings = computed(() => route.name === "maint.failure.config");
const cases = computed(() => route.meta.menuPath === "/maint/failures");
const allowed = computed(() => !!auth.user?.id && !lost.value
  && (settings.value ? auth.can("maint:config:edit") : auth.can("maint:wo:view"))
  && (!cases.value || auth.can("maint:case:view"))
  && (route.name !== "maint.work-order.form" || auth.can("maint:wo:create"))
  && flattenMenuTree(auth.user.menus).some(m => m.routePath === route.meta.menuPath));
watch(() => auth.user, () => { epoch.value++; lost.value = false; }, { deep: true, flush: "sync" });
provide(inspectionAccessLost, () => { lost.value = true; });
</script>

<template>
  <main
    v-if="allowed"
    :key="epoch + route.fullPath"
    class="inspection repair"
  >
    <FailureSettings v-if="settings" />
    <FailureCases v-else-if="cases" />
    <RepairForm v-else-if="route.name === 'maint.work-order.form'" />
    <RepairDetail
      v-else-if="route.params.id"
      :id="String(route.params.id)"
    />
    <RepairList v-else />
  </main>
  <p
    v-else
    role="alert"
  >
    当前账号无权查看此工单入口，请刷新菜单。
  </p>
</template>

<style>
.repair { min-width: 0; }
.repair .scroll { overflow: auto; }
.repair table { border-collapse: collapse; width: 100%; text-align: left; }
.repair td, .repair th { padding: 9px; border-bottom: 1px solid var(--c-line); white-space: nowrap; }
.repair .wrap { max-width: 30rem; min-width: 12rem; white-space: normal; overflow-wrap: anywhere; }
.repair [role=alert] { color: var(--c-danger, #a7251c); }
.repair fieldset { min-width: 0; border: 1px solid var(--c-line); padding: 14px; }
.repair img { max-width: min(100%, 360px); }
</style>
