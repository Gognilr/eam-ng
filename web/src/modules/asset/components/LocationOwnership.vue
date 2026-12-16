<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { queryOptions, useQueries, useQuery } from "@tanstack/vue-query";
import type { components } from "@/api/generated/schema";
import { getOwnerHistory, getOwnerName, ownershipPageSize } from "@/api/location-ownership";
import { useAuthStore } from "@/app/stores/auth";
import PageList from "@/components/PageList/PageList.vue";
import { formatDateTime } from "@/utils/date-time";
import { isAssetId } from "../use-ledger-filters";
import AssetReadState from "./AssetReadState.vue";

const props = defineProps<{ node: components["schemas"]["LocationRef"] }>();
const auth = useAuthStore();
const allowed = computed(() => auth.can("asset:location:view") && isAssetId(props.node.id));
const canName = computed(() => auth.can("sys:org:view"));
const open = ref(false);
const page = ref(1);
watch(() => auth.user, () => { open.value = false; }, { deep: true, flush: "sync" });

// Q-432：只有当前已选节点通过范围校验且用户主动打开时，才查本级的设置历史。
const history = useQuery({
  queryKey: computed(() => ["asset", "location-ownership", props.node.id, page.value] as const),
  enabled: computed(() => allowed.value && open.value),
  queryFn: async ({ queryKey: [, , id, current], signal }) => {
    if (!isAssetId(id)) throw new Error("请重新选择位置。");
    const result = await getOwnerHistory(id, current, signal);
    const { items, total } = result;
    if (result.page !== current || result.size !== ownershipPageSize || !Array.isArray(items)
      || total == null || !Number.isSafeInteger(total) || total < items.length || items.length > ownershipPageSize
      || items.some((row) => row?.locationId !== id || !isAssetId(row.id))
      || new Set(items.map((row) => row.id)).size !== items.length) {
      throw new Error("无法核对属地变更与当前位置，请重新读取。");
    }
    return { id, page: current, items, total };
  },
  staleTime: 0,
  gcTime: 0,
});
const rows = computed(() => open.value && allowed.value && history.isSuccess.value
  && !history.isPaused.value && !history.isFetching.value
  && history.data.value?.id === props.node.id && history.data.value?.page === page.value
  ? history.data.value : undefined);

// 只按本页实际 ID 读当前目录。名称不可见不等于该位置没有属地；也不能拿现名补历史快照。
const units = useQueries({
  queries: () => {
    if (!canName.value || !rows.value) return [];
    const ids = [props.node.effectiveOwnerOrgId, ...rows.value.items.flatMap((row) => [row.oldOwnerOrgId, row.newOwnerOrgId])];
    return Array.from(new Set(ids.filter(isAssetId)), (id) => queryOptions({
      queryKey: ["asset", "location-unit", props.node.id, id],
      queryFn: ({ signal }) => getOwnerName(id, signal),
      staleTime: 0,
      gcTime: 0,
    }));
  },
});

function unitLabel(id?: string) {
  if (id == null) return "按上级继承";
  if (!isAssetId(id)) return "单位待核对";
  if (!canName.value) return "已指定";
  const match = units.value.find((unit) => unit.isSuccess && !unit.isFetching && !unit.isPaused && unit.data?.id === id);
  return match?.data?.name || "已指定（名称暂不可用）";
}

const current = computed(() => {
  const { ownerOrgId, effectiveOwnerOrgId } = props.node;
  if (ownerOrgId == null && effectiveOwnerOrgId == null) return { name: "暂无生效属地" };
  if (!isAssetId(effectiveOwnerOrgId) || (ownerOrgId != null && ownerOrgId !== effectiveOwnerOrgId)) {
    return { name: "生效属地待核对" };
  }
  return { name: unitLabel(effectiveOwnerOrgId), source: ownerOrgId ? "本级指定" : "继承上级" };
});
</script>

<template>
  <button
    v-if="allowed"
    type="button"
    class="ownership-link"
    data-location-ownership
    aria-haspopup="dialog"
    @click="page = 1; open = true"
  >
    查看属地与变更
  </button>
  <el-dialog
    v-if="allowed"
    v-model="open"
    destroy-on-close
    title="属地与变更"
    width="min(700px, 94vw)"
    top="7vh"
  >
    <AssetReadState
      v-if="open"
      :allowed="allowed"
      :loading="history.isFetching.value || history.isPending.value"
      :paused="history.isPaused.value"
      :error="history.error.value"
      @retry="history.refetch()"
    >
      <div
        v-if="rows"
        class="ownership"
      >
        <header class="tool-heading">
          <h2>
            <span
              v-if="node.tagNo"
              class="font-mono"
            >{{ node.tagNo }}</span>
            {{ node.name || node.code || '已选位置' }}
          </h2>
          <span v-if="node.version != null">位置版本 {{ node.version }}</span>
        </header>
        <p class="effective">
          当前生效属地
          <strong>{{ current.name }}</strong>
          <span v-if="current.source">{{ current.source }}</span>
        </p>
        <p class="legend">
          {{ canName ? '单位名称取自当前目录，不代表变更时的名称。' : '当前账号不能查看单位名称，已指定的单位只显示“已指定”。' }}
          变更前后只列本级设置，不推算当时的生效属地。
        </p>
        <PageList
          title="本级属地变更"
          heading-level="h2"
          :page="page"
          :total="rows.total"
          :page-size="ownershipPageSize"
          @page-change="page = $event"
        >
          <template #toolbar>
            <span>北京时间</span>
          </template>
          <ol v-if="rows.items.length">
            <li
              v-for="row in rows.items"
              :key="row.id"
            >
              <div class="tool-heading">
                <time class="font-mono">{{ formatDateTime(row.changedAt, '时间未提供') }}</time>
                <span v-if="row.affectedCount != null">影响下级 {{ row.affectedCount }} 个</span>
                <span v-else>影响数量未提供</span>
              </div>
              <p class="transition">
                <span>{{ unitLabel(row.oldOwnerOrgId) }}</span>
                <span aria-label="变更为">→</span>
                <span>{{ unitLabel(row.newOwnerOrgId) }}</span>
              </p>
              <p class="reason">
                {{ row.reason || '未提供变更原因' }}
              </p>
            </li>
          </ol>
          <p
            v-else
            role="status"
          >
            {{ page === 1 ? '暂无本级属地变更记录。' : '本页已无记录。' }}
            <el-button
              v-if="page > 1"
              @click="page = 1"
            >
              返回第一页
            </el-button>
          </p>
        </PageList>
      </div>
    </AssetReadState>
    <template #footer>
      <el-button @click="open = false">
        关闭
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.ownership-link { display: block; width: 100%; padding: 8px 12px; color: var(--c-ink); background: transparent; border: 0; border-bottom: 1px solid var(--c-line); text-align: left; cursor: pointer; }
.ownership { color: var(--c-text); font-size: 13px; overflow-wrap: anywhere; line-height: 1.5; }
.ownership .tool-heading, .legend, .reason { color: var(--c-text-2); }
h2 { margin: 0; font: 700 18px/1.5 var(--font-heading); color: var(--c-text); }
p, ol { margin: 0; }
.effective, .transition { display: flex; flex-wrap: wrap; align-items: baseline; gap: 4px 12px; }
.effective { padding-block: 10px 6px; }
.effective strong { font-size: 15px; }
.legend { margin-bottom: 14px; }
.ownership :deep(.page-list-title) { font: 700 15px/1.5 var(--font-heading); }
.ownership :deep(.page-list-pagination) { flex-wrap: wrap; }
ol { list-style: none; padding: 0; max-height: 40vh; overflow-y: auto; }
li + li { margin-top: 10px; padding-top: 10px; border-top: 1px solid var(--c-line); }
.transition { font-weight: 700; margin-block: 4px; }
.reason { white-space: pre-wrap; }
</style>
