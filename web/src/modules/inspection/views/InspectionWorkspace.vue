<script setup lang="ts">
import { computed, defineAsyncComponent, provide, ref, watch } from "vue";
import { useRoute } from "vue-router";
import { flattenMenuTree } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";
import { inspectionAccessLost } from "../requests";
import "../inspection.css";

const auth = useAuthStore();
const route = useRoute();
const denied = ref(false);
const revision = ref(0);
const views = {
  special: defineAsyncComponent(() => import("./SpecialView.vue")),
  care: defineAsyncComponent(() => import("./CareView.vue")),
  risk: defineAsyncComponent(() => import("./RiskView.vue")),
  hazard: defineAsyncComponent(() => import("./HazardView.vue")),
  standard: defineAsyncComponent(() => import("./StandardView.vue")),
  catalog: defineAsyncComponent(() => import("./CatalogListView.vue")),
  "catalog-detail": defineAsyncComponent(() => import("./CatalogDetailView.vue")),
  plans: defineAsyncComponent(() => import("./PlanListView.vue")),
  plan: defineAsyncComponent(() => import("./PlanDetailView.vue")),
  tasks: defineAsyncComponent(() => import("./TaskView.vue")),
  "task-detail": defineAsyncComponent(() => import("./TaskDetailView.vue")),
  records: defineAsyncComponent(() => import("./RecordListView.vue")),
  record: defineAsyncComponent(() => import("./RecordDetailView.vue")),
  anomalies: defineAsyncComponent(() => import("./AnomalyListView.vue")),
  "anomaly-detail": defineAsyncComponent(() => import("./AnomalyDetailView.vue")),
  "anomaly-report": defineAsyncComponent(() => import("./AnomalyReportView.vue")),
};
const view = computed(() => views[route.meta.workspace as keyof typeof views]);
const allowed = computed(() => {
  const permission = route.meta.inspectionPermission;
  return (
    !!auth.user?.id &&
    typeof permission === "string" &&
    auth.can(permission) &&
    (route.name !== "inspection.task.record" || auth.can("inspection:task:view")) &&
    flattenMenuTree(auth.user.menus).some((menu) => menu.routePath === route.meta.menuPath)
  );
});
watch(
  () => auth.user,
  () => {
    revision.value += 1;
    denied.value = false;
  },
  { deep: true, flush: "sync" },
);

provide(inspectionAccessLost, () => {
  denied.value = true;
});
</script>

<template>
  <div class="inspection">
    <p
      v-if="!allowed || denied"
      role="alert"
    >
      当前入口不可用，请从已获权的菜单进入。
    </p>
    <component
      :is="view"
      v-else-if="view"
      :key="route.fullPath + '/' + revision"
    />
  </div>
</template>
