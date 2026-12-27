<script setup lang="ts">
import EquipmentApplication from "../components/EquipmentApplication.vue";
import AssetLabelButton from "../components/AssetLabelButton.vue";
import { labelTarget, useLabelBatch } from "../use-label-batch";
import { computed, ref, toRef } from "vue";
import { useRoute, useRouter } from "vue-router";
import { useQuery, useQueryClient } from "@tanstack/vue-query";
import { assetPageSize, listAssets, type AssetListKind } from "@/api/asset";
import { localRegisteredRoute } from "@/app/router";
import PageList from "@/components/PageList/PageList.vue";
import SearchForm from "@/components/SearchForm/SearchForm.vue";
import DataTable from "@/components/DataTable/DataTable.vue";
import { formatDateTime } from "@/utils/date-time";
import AssetReadState from "../components/AssetReadState.vue";
import EquipmentState from "../components/EquipmentState.vue";
import LedgerTree from "../components/LedgerTree.vue";
import { assetLists, changeStates, changeTypes, currentTag, describeCode, useAssetAccess } from "../presentation";
import { isAssetId, useLedgerFilters } from "../use-ledger-filters";
import { useLedgerReturn } from "../use-ledger-return";

const props = defineProps<{ kind: AssetListKind }>();
const route = useRoute();
const router = useRouter();
const allowed = useAssetAccess(toRef(props, "kind"));
const { form, canLocate, canClassify, issue, filters, apply, select, reset } = useLedgerFilters();
const equipment = computed(() => props.kind === "equipment");
const showTrees = computed(() => equipment.value && allowed.value && (canLocate.value || canClassify.value));
const page = computed(() => {
  const raw = route.query.page;
  return typeof raw === "string" && /^[1-9]\d{0,8}$/.test(raw) ? Number(raw) : 1;
});
const readable = computed(() => allowed.value && !issue.value && route.path === assetLists[props.kind].path);
const cache = useQueryClient();
const list = useQuery({
  queryKey: computed(() => ["asset", "list", props.kind, page.value, equipment.value ? filters.value : undefined] as const),
  queryFn: async ({ queryKey: [, , kind, current, criteria], signal }) => {
    const result = await listAssets(kind, current, criteria, signal);
    if (result.kind === "equipment" && criteria?.history && result.items?.some((row) =>
      !isAssetId(row.id) || !isAssetId(row.installationId) || !isAssetId(row.locationId) || !row.installedAt)) {
      throw new Error("未能核对实物与安装记录，请重新读取。");
    }
    return result;
  },
  enabled: readable,
  staleTime: 0,
});
const data = computed(() => readable.value && list.isSuccess.value && !list.isPaused.value && !list.isFetching.value
  && list.data.value?.kind === props.kind && list.data.value.page === page.value ? list.data.value : undefined);
const root = ref<HTMLElement>();
const { remember: rememberLedgerReturn } = useLedgerReturn(root, computed(() => data.value?.kind === "equipment"));
const rows = computed(() => {
  const source = data.value;
  if (source?.kind === "equipment") {
    return (source.items ?? []).map((item) => {
      // 当前安装查询不接纳历史段。仅保留异常行的位置，不提供实物链接或制签对象。
      if (filters.value.locationId && !filters.value.history
        && (!isAssetId(item.id) || !isAssetId(item.locationId) || item.installationId != null
          || item.installedAt != null || item.removedAt != null)) {
        return { unverified: true, tag: "未能核对当前安装" };
      }
      return {
        ...item,
        // 同一台设备可能多次装回原位。行键不能用设备 ID，档案链接却必须用设备 ID。
        id: item.installationId ?? item.id, number: item.equipCode, label: labelTarget("equipment", item),
        tag: filters.value.history ? item.tagNo || "未提供位号" : currentTag(item),
        target: destination(item.id, filters.value.history ? item.installationId : undefined),
      };
    });
  }
  return (source?.items ?? []).map((change) => ({
    ...change, number: change.docNo, target: destination(change.id),
    change: describeCode(changeTypes, change.changeType), state: describeCode(changeStates, change.status),
  }));
});
const equipmentColumns = computed(() => [
  ...(batch.enabled ? [{ key: "label", label: "制签" }] : []),
  { key: "tag", label: filters.value.history ? "安装位号" : "当前位号" },
  { key: "name", label: "设备名称" }, { key: "number", label: "实物编码" },
  ...(filters.value.history ? [{ key: "interval", label: "安装区间（北京时间）" }] : []),
  { key: "condition", label: "使用状态 / 技术状况" },
]);
const changeColumns = [
  { key: "number", label: "申请单号" }, { key: "change", label: "变动类型" },
  { key: "equipmentCode", label: "设备编码" }, { key: "equipmentName", label: "申请时名称" },
  { key: "applicantName", label: "申请人" }, { key: "state", label: "状态" },
];
const searchFields = [{ key: "q", label: "位号、设备编码或名称", placeholder: "输入关键词，按回车查询" }];
const keyword = computed(() => form.value.q.trim());
const labelScope = computed(() => readable.value && equipment.value && keyword.value === (filters.value.q ?? "")
  ? route.fullPath : undefined);
const batch = useLabelBatch("equipment", computed(() => !filters.value.history && data.value ? labelScope.value : undefined));
// hardcode-ok: 查询接口 q 参数的长度上限，与 P3 检索一致，不是业务阈值。
const keywordLimit = 200;
const tooLong = computed(() => keyword.value.length > keywordLimit);
function submit(): void {
  if (tooLong.value) return;
  if (page.value === 1 && keyword.value === (filters.value.q ?? "")) {
    if (readable.value && !list.isFetching.value) refresh();
  } else apply({ ...filters.value, q: keyword.value });
}
function refresh() {
  void list.refetch();
  // 刷新时一起核对所选位置，旧组和附属关系随原位置详情撤下。
  if (equipment.value && filters.value.locationId && canLocate.value) {
    void cache.refetchQueries({ queryKey: ["asset", "ledger-node", "location", filters.value.locationId], exact: true });
  }
}
function locate(locationId: string) {
  if (!canLocate.value || !readable.value || !isAssetId(locationId)) return;
  if (filters.value.locationId === locationId && !filters.value.history && page.value === 1) {
    refresh();
  } else apply({ ...filters.value, locationId, history: false });
}
function changePage(current: number): void {
  if (equipment.value) apply(filters.value, current);
  else void router.replace({ path: assetLists.change.path, query: { page: String(current) } });
}
function destination(id?: string, installationId?: string): string | undefined {
  if (!isAssetId(id)) return;
  const detail = localRegisteredRoute(assetLists[props.kind].path + "/" + id);
  return detail && isAssetId(installationId) ? detail + "?installationId=" + installationId : detail;
}
</script>

<template>
  <section
    ref="root"
    class="tool-page"
    :class="{ ledger: equipment, 'with-trees': showTrees }"
    :data-page-code="equipment ? 'asset.equipment.list' : 'asset.change.list'"
  >
    <aside
      v-if="showTrees"
      aria-label="台账范围"
    >
      <LedgerTree
        v-if="canLocate"
        kind="location"
        :label-scope="labelScope"
        :selected="filters.locationId"
        @select="select('location', $event)"
        @locate="locate"
      />
      <LedgerTree
        v-if="canClassify"
        kind="class"
        :selected="filters.classId"
        @select="select('class', $event)"
      />
    </aside>
    <PageList
      :title="assetLists[kind].title"
      :page="page"
      :page-size="assetPageSize"
      :total="data?.total ?? 0"
      @page-change="changePage"
    >
      <template #toolbar>
        <AssetLabelButton
          v-if="batch.enabled"
          kind="equipment"
          :items="batch.items"
        />
        <EquipmentApplication
          v-if="equipment && readable && !filters.history"
          @updated="list.refetch()"
        />
        <router-link
          v-if="equipment && allowed && localRegisteredRoute('/search')"
          to="/search?types=EQUIPMENT"
        >
          全文检索
        </router-link>
        <el-button
          v-if="readable"
          :loading="list.isFetching.value"
          @click="refresh"
        >
          刷新
        </el-button>
      </template>
      <template
        v-if="equipment && allowed"
        #filters
      >
        <div class="ledger-filters">
          <SearchForm
            v-model="form"
            :fields="searchFields"
            @submit="submit"
          />
          <button
            class="reset"
            type="button"
            @click="reset"
          >
            重置
          </button>
          <label v-if="canLocate">
            <input
              type="checkbox"
              :checked="filters.history"
              @change="apply({ ...filters, history: !filters.history })"
            >
            按历史安装展开
          </label>
        </div>
        <p
          v-if="tooLong"
          role="alert"
          class="tool-error"
        >
          关键词不能超过 {{ keywordLimit }} 个字符。
        </p>
        <p
          v-else-if="keyword !== (filters.q || '')"
          class="page-note"
        >
          尚未提交，当前结果仍按{{ filters.q ? '“' + filters.q + '”' : '原条件' }}查询。
        </p>
      </template>
      <p
        v-if="issue"
        role="alert"
      >
        {{ issue }}
      </p>
      <AssetReadState
        v-else
        :allowed="allowed"
        :loading="list.isFetching.value"
        :paused="list.isPaused.value"
        :error="list.error.value"
        @retry="refresh"
      >
        <div
          v-if="data?.kind === 'equipment'"
          class="scope"
          role="status"
        >
          <span>
            {{ filters.history ? "安装履历" : "当前台账" }}
            <strong class="font-mono">{{ data.total }}</strong>{{ filters.history ? " 条" : " 台" }}
          </span>
          <span v-if="filters.locationId || filters.classId">含所选节点及有权查看的下级</span>
          <span v-if="filters.history">位号取自关联位置现有资料，已拆记录不显示当前状态。</span>
        </div>
        <DataTable
          v-if="rows.length"
          :columns="equipment ? equipmentColumns : changeColumns"
          :rows="rows"
          :class="{ 'with-labels': batch.enabled }"
        >
          <template #cell-label="{ value }">
            <input
              v-if="value && typeof value === 'object' && 'code' in value"
              v-model="batch.items"
              type="checkbox"
              :value="value"
              :aria-label="'勾选 ' + value.code"
            >
            <span v-else>资料不全</span>
          </template>
          <template #cell-number="{ row }">
            <router-link
              v-if="row.target"
              :to="String(row.target)"
              class="font-mono"
              :data-ledger-return-link="equipment ? '' : undefined"
              @click.capture="rememberLedgerReturn($event, String(row.target))"
            >
              {{ row.number || '查看详情' }}
            </router-link>
            <span v-else>{{ row.number || '未提供' }}</span>
          </template>
          <template #cell-equipmentCode="{ value }">
            <span class="font-mono">{{ value || '未提供' }}</span>
          </template>
          <template #cell-tag="{ value, row }">
            <span class="font-mono">{{ value }}</span>
            <small v-if="filters.locationId && !filters.history && !row.unverified">
              {{ row.locationId === filters.locationId ? "所选位置" : "下级位置" }}
            </small>
          </template>
          <template #cell-interval="{ row }">
            <div class="interval">
              <span class="font-mono">{{ formatDateTime(String(row.installedAt)) }} 起</span>
              <span
                v-if="row.removedAt"
                class="font-mono"
              >{{ formatDateTime(String(row.removedAt)) }} 止</span>
              <strong v-else-if="row.useStatus || row.techStatus">当前在位</strong>
              <span v-else>未登记拆下</span>
            </div>
          </template>
          <template #cell-condition="{ row }">
            <span v-if="row.unverified">请刷新核对</span>
            <span
              v-else-if="filters.history && row.removedAt"
              class="removed"
            >已拆下 · 状态请查履历</span>
            <span
              v-else-if="filters.history && !row.useStatus && !row.techStatus"
              class="uncertain"
            >在位状态未核实</span>
            <EquipmentState
              v-else
              :usage="String(row.useStatus ?? '')"
              :technical="String(row.techStatus ?? '')"
            />
          </template>
        </DataTable>
        <p
          v-else
          role="status"
        >
          <template v-if="page > 1">
            本页已无记录，请返回上一页或刷新。
            <el-button @click="changePage(1)">
              返回第一页
            </el-button>
          </template>
          <template v-else-if="equipment">
            当前范围内没有匹配的{{ filters.history ? "安装记录" : "设备" }}，请调整条件或重置后再查。
          </template>
          <template v-else>
            当前范围内暂无可查看的记录，可稍后刷新。
          </template>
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
.ledger { align-items: start; grid-template-columns: minmax(0, 1fr); }
.ledger.with-trees { grid-template-columns: clamp(206px, 18vw, 272px) minmax(0, 1fr); }
.ledger aside { display: grid; gap: 12px; min-width: 0; }
.ledger :deep(.page-list-title) { font: 700 24px var(--font-heading); }
.ledger :deep(.page-list-heading) { min-height: 60px; }
.ledger :deep(.page-list-toolbar) { font-size: 13px; gap: 16px; }
.ledger-filters { display: flex; align-items: flex-end; flex-wrap: wrap; gap: 10px; font-size: 13px; }
.ledger-filters :deep(.search-form) { flex: 1 1 300px; min-width: 0; }
.ledger-filters :deep(.search-field) { flex: 1; }
.ledger-filters :deep(.search-field input) { min-width: 0; width: 100%; border-radius: 3px; border-color: var(--c-line-strong); font-size: 14px; }
.ledger-filters :deep(button[type=submit]) { border-radius: 3px; background: var(--c-ink); border-color: var(--c-ink); font-size: 13px; }
.reset { min-height: 34px; padding: 0 13px; border: 1px solid var(--c-line-strong); border-radius: 3px; background: transparent; color: inherit; cursor: pointer; }
.ledger-filters > label { display: flex; gap: 6px; align-items: center; min-height: 34px; margin-inline: 8px; cursor: pointer; }
.ledger-filters input[type=checkbox] { width: 15px; height: 15px; margin: 0; accent-color: var(--c-ink); }
.scope { display: flex; flex-wrap: wrap; align-items: center; gap: 4px 16px; margin-bottom: 12px; color: var(--c-text-2); font-size: 12px; }
.scope span:first-child { color: var(--c-text); }
.scope strong { margin-left: 5px; font-size: 14px; }
.ledger :deep(.data-table th) { background: var(--c-surface-2); }
.ledger :deep(.data-table td) { height: 42px; padding-block: 5px; vertical-align: middle; }
.ledger :deep(.data-table-wrap:not(.with-labels) td:nth-child(3)), .ledger :deep(.with-labels td:nth-child(4)) { white-space: nowrap; }
.with-labels input { width: 16px; height: 16px; accent-color: var(--c-ink); cursor: pointer; }
.ledger small { display: block; color: var(--c-text-2); font-size: 12px; }
.interval { display: grid; line-height: 1.4; font-size: 12px; white-space: nowrap; }
.removed { color: var(--c-text-2); }
.uncertain { color: var(--c-warn-text); }
.ledger .page-note { overflow-wrap: anywhere; }
@media (max-width: 1080px) {
  .ledger.with-trees { grid-template-columns: minmax(0, 1fr); }
  .ledger aside { grid-template-columns: repeat(auto-fit, minmax(min(200px, 100%), 1fr)); }
}
@media (max-width: 480px) {
  .ledger :deep(.with-labels .data-table) { table-layout: fixed; }
  .ledger :deep(.with-labels .data-table :is(th, td)) { padding-inline: 2px; white-space: normal; }
  .ledger :deep(.with-labels th:first-child) { width: 34px; }
  .ledger :deep(.with-labels th:nth-child(4)) { width: 82px; }
  .ledger :deep(.with-labels th:last-child) { width: 61px; }
  .ledger :deep(.with-labels .equipment-state) { display: grid; gap: 2px; }
}
</style>
