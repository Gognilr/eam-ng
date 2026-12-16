<script setup lang="ts">
import { computed, toRef } from "vue";
import { useRoute, useRouter } from "vue-router";
import { useQuery } from "@tanstack/vue-query";
import { assetPageSize, listAssets, type AssetListKind } from "@/api/asset";
import { localRegisteredRoute } from "@/app/router";
import PageList from "@/components/PageList/PageList.vue";
import DataTable from "@/components/DataTable/DataTable.vue";
import AssetReadState from "../components/AssetReadState.vue";
import EquipmentState from "../components/EquipmentState.vue";
import { assetLists, changeStates, changeTypes, currentTag, describeCode, useAssetAccess } from "../presentation";

const props = defineProps<{ kind: AssetListKind }>();
const route = useRoute();
const router = useRouter();
const allowed = useAssetAccess(toRef(props, "kind"));
const page = computed(() => {
  const raw = route.query.page;
  return typeof raw === "string" && /^[1-9]\d{0,8}$/.test(raw) ? Number(raw) : 1;
});
const list = useQuery({
  queryKey: computed(() => ["asset", "list", props.kind, page.value] as const),
  queryFn: ({ queryKey: [, , kind, current] }) => listAssets(kind, current),
  enabled: allowed,
  refetchOnMount: "always",
});
const data = computed(() => allowed.value && list.isSuccess.value && !list.isPaused.value
  && list.data.value?.kind === props.kind && list.data.value.page === page.value ? list.data.value : undefined);
const rows = computed(() => {
  const source = data.value;
  if (source?.kind === "equipment") {
    return (source.items ?? []).map((equipment) => ({
      ...equipment, number: equipment.equipCode, tag: currentTag(equipment),
    }));
  }
  return (source?.items ?? []).map((change) => ({
    ...change, number: change.docNo,
    change: describeCode(changeTypes, change.changeType), state: describeCode(changeStates, change.status),
  }));
});
const equipmentColumns = [
  { key: "number", label: "设备编码" }, { key: "name", label: "设备名称" },
  { key: "tag", label: "当前位号" }, { key: "condition", label: "使用状态 / 技术状况" },
];
const changeColumns = [
  { key: "number", label: "申请单号" }, { key: "change", label: "变动类型" },
  { key: "equipmentCode", label: "设备编码" }, { key: "equipmentName", label: "申请时名称" },
  { key: "applicantName", label: "申请人" }, { key: "state", label: "状态" },
];
function changePage(current: number): void {
  void router.replace({ path: assetLists[props.kind].path, query: { page: String(current) } });
}
function destination(id: unknown): string | undefined {
  return typeof id === "string" ? localRegisteredRoute(assetLists[props.kind].path + "/" + id) : undefined;
}
</script>

<template>
  <section
    class="tool-page"
    :data-page-code="kind === 'equipment' ? 'asset.equipment.list' : 'asset.change.list'"
  >
    <PageList
      :title="assetLists[kind].title"
      :page="page"
      :page-size="assetPageSize"
      :total="data?.total ?? 0"
      @page-change="changePage"
    >
      <template #toolbar>
        <router-link
          v-if="kind === 'equipment' && allowed && localRegisteredRoute('/search')"
          to="/search?types=EQUIPMENT"
        >
          按位号、编码或名称检索
        </router-link>
        <el-button
          v-if="allowed"
          :loading="list.isFetching.value"
          @click="list.refetch()"
        >
          刷新
        </el-button>
      </template>
      <AssetReadState
        :allowed="allowed"
        :loading="list.isFetching.value"
        :paused="list.isPaused.value"
        :error="list.error.value"
        @retry="list.refetch()"
      >
        <DataTable
          v-if="rows.length"
          :columns="kind === 'equipment' ? equipmentColumns : changeColumns"
          :rows="rows"
        >
          <template #cell-number="{ row }">
            <router-link
              v-if="destination(row.id)"
              :to="destination(row.id)!"
              class="font-mono"
            >
              {{ row.number || '查看详情' }}
            </router-link>
            <span v-else>{{ row.number || '未提供' }}</span>
          </template>
          <template #cell-equipmentCode="{ value }">
            <span class="font-mono">{{ value || '未提供' }}</span>
          </template>
          <template #cell-tag="{ value }">
            <span class="font-mono">{{ value }}</span>
          </template>
          <template #cell-condition="{ row }">
            <EquipmentState
              :usage="String(row.useStatus ?? '')"
              :technical="String(row.techStatus ?? '')"
            />
          </template>
        </DataTable>
        <p
          v-else
          role="status"
        >
          {{ page > 1 ? "本页已无记录，请返回上一页或刷新。" : "当前范围内暂无可查看的记录，可稍后刷新。" }}
          <el-button
            v-if="page > 1"
            @click="changePage(1)"
          >
            返回第一页
          </el-button>
        </p>
      </AssetReadState>
    </PageList>
  </section>
</template>

<style scoped>
.tool-page :deep(.data-table) { font-size: 13px; }
.tool-page :deep(.data-table td) { overflow-wrap: anywhere; }
.tool-page :deep(.data-table th) { white-space: nowrap; }
.tool-page :deep(.page-list-heading), .tool-page :deep(.page-list-toolbar) { flex-wrap: wrap; padding-block: 5px; }
</style>
