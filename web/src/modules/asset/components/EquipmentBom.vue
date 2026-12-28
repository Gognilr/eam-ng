<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useQuery } from "@tanstack/vue-query";
import { assetPageSize } from "@/api/asset";
import { getBom, getBomModelName, type BomScope } from "@/api/equipment-bom";
import type { components } from "@/api/generated/schema";
import { localRegisteredRoute } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";
import PageList from "@/components/PageList/PageList.vue";
import DataTable from "@/components/DataTable/DataTable.vue";
import { assetUuid } from "../history-display";
import AssetReadState from "./AssetReadState.vue";

const props = defineProps<{ equipment: components["schemas"]["EquipmentArchiveRef"]; selectedInstallation: boolean }>();
const auth = useAuthStore();
const equipmentId = computed(() => assetUuid(props.equipment.id));
const modelId = computed(() => assetUuid(props.equipment.modelId));
const allowed = computed(() => !!equipmentId.value && auth.can("asset:equipment:view") && auth.can("asset:bom:edit"));
const open = ref(false);
const scope = ref<BomScope>("equipment");
const page = ref(1);
const owner = computed(() => scope.value === "model" ? modelId.value : equipmentId.value);
const isModel = computed(() => scope.value === "model");
watch(() => auth.user, () => { open.value = false; }, { deep: true, flush: "sync" });

function select(next: BomScope) {
  if (scope.value === next) return;
  page.value = 1;
  scope.value = next;
}
function toggle() {
  if (!open.value) {
    scope.value = "equipment";
    page.value = 1;
  }
  open.value = !open.value;
}

// Q-555/Q-557: 只有明确归属的两个分支。空列表、拒绝及错误都不触发另一分支。
const bom = useQuery({
  queryKey: computed(() => ["asset", "bom", equipmentId.value, scope.value, owner.value, page.value] as const),
  enabled: computed(() => allowed.value && open.value && !!owner.value),
  queryFn: async ({ queryKey: [, , equipment, kind, id, index], signal }) => {
    if (!id || !equipment) throw new Error("请刷新档案后重新读取。");
    const result = await getBom(kind, id, index, signal);
    const { items, total } = result;
    if (result.page !== index || result.size !== assetPageSize || !Array.isArray(items)
      || total == null || !Number.isSafeInteger(total) || total < items.length || items.length > assetPageSize
      || items.some((row) => !assetUuid(row?.id) || (kind === "model"
        ? row.modelId !== id || row.equipmentId != null
        : row.equipmentId !== id || row.modelId != null))
      || new Set(items.map((row) => row.id)).size !== items.length) {
      throw new Error("无法核对清单与所选对象，请重新读取。");
    }
    return { equipment, kind, id, index, items, total };
  },
  staleTime: 0,
  gcTime: 0,
});
const result = computed(() => {
  const data = bom.data.value;
  return allowed.value && open.value && bom.isSuccess.value && !bom.isPaused.value && !bom.isFetching.value
    && data && data.equipment === equipmentId.value && data.kind === scope.value
    && data.id === owner.value && data.index === page.value ? data : undefined;
});

// 型号 BOM 的 READ 不等于型号目录维护权限。两套权限各自判断；缺目录权限也可读合法 BOM。
const canReadModel = computed(() => !!result.value && isModel.value
  && auth.can("asset:model:edit") && auth.can("asset:class:view"));
const modelName = useQuery({
  queryKey: computed(() => ["asset", "bom-model-name", equipmentId.value, modelId.value, assetUuid(props.equipment.classId)] as const),
  enabled: canReadModel,
  queryFn: ({ queryKey: [, , , id, classification], signal }) => {
    if (!id) throw new Error("请刷新档案后重新读取。");
    return getBomModelName(id, classification, signal);
  },
  staleTime: 0,
  gcTime: 0,
});
const modelNumber = computed(() => canReadModel.value && modelName.isSuccess.value && !modelName.isPaused.value
  && !modelName.isFetching.value && modelName.data.value?.id === modelId.value
  ? modelName.data.value?.number : undefined);

const columns = [
  { key: "version", label: "明细版本" }, { key: "partName", label: "部件" }, { key: "qty", label: "用量" }, { key: "keySpare", label: "关键备件" },
  { key: "minStockQty", label: "最低储备量" }, { key: "u8InvCode", label: "U8 存货编码" }, { key: "remark", label: "备注" },
];
</script>

<template>
  <section
    v-if="allowed"
    class="panel bom"
    data-page-code="asset.bom.detail"
  >
    <header class="tool-heading">
      <h2>物料清单（BOM）</h2>
      <el-button
        data-bom-toggle
        :aria-expanded="open"
        @click="toggle"
      >
        {{ open ? '收起' : '查看清单' }}
      </el-button>
    </header>
    <template v-if="open">
      <p class="page-note">
        设备与型号清单独立，不继承或合并。用量、编码和最低储备量来自登记，不代表可用库存。未提供的库存为未知。
        <router-link
          v-if="!selectedInstallation && localRegisteredRoute('/imports')"
          :to="{ path: '/imports', query: { definition: 'T13_BOM' } }"
        >
          按版本导入配件关联
        </router-link>
        <span v-if="selectedInstallation">此处展示当前档案的清单，不是该安装时点的快照。</span>
      </p>
      <div
        class="tool-toolbar scopes"
        role="group"
        aria-label="清单归属"
      >
        <el-button
          data-bom-scope="equipment"
          :type="isModel ? 'default' : 'primary'"
          :aria-pressed="!isModel"
          @click="select('equipment')"
        >
          本设备 BOM
        </el-button>
        <el-button
          data-bom-scope="model"
          :type="isModel ? 'primary' : 'default'"
          :aria-pressed="isModel"
          @click="select('model')"
        >
          关联型号 BOM
        </el-button>
      </div>
      <p
        v-if="isModel && !modelId"
        role="status"
      >
        {{ equipment.modelId == null ? '当前档案未关联型号。' : '无法核对档案中的型号，请刷新档案。' }}
      </p>
      <AssetReadState
        v-else
        :allowed="allowed"
        :loading="bom.isFetching.value || bom.isPending.value"
        :paused="bom.isPaused.value"
        :error="bom.error.value"
        @retry="bom.refetch()"
      >
        <PageList
          v-if="result"
          :title="isModel ? '关联型号有效明细' : '本设备有效明细'"
          heading-level="h2"
          :page="page"
          :total="result.total"
          :page-size="assetPageSize"
          @page-change="page = $event"
        >
          <template #toolbar>
            <span v-if="!isModel">实物 <span class="font-mono">{{ equipment.equipCode || '编码未提供' }}</span></span>
            <span v-else-if="modelNumber">当前型号 <span class="font-mono">{{ modelNumber }}</span></span>
            <span v-else-if="canReadModel && modelName.isFetching.value">正在核对型号编号…</span>
            <span v-else>型号编号暂不可读取</span>
          </template>
          <DataTable
            v-if="result.items.length"
            :rows="result.items"
            :columns="columns"
          >
            <template #cell-partName="{ row, value }">
              <strong>{{ value || '名称未提供' }}</strong>
              <span
                v-if="row.partCode"
                class="part-code font-mono"
              >{{ row.partCode }}</span>
            </template>
            <template #cell-qty="{ row, value }">
              <span class="font-mono">{{ value == null ? '未登记' : value }}{{ row.unit ? ' ' + row.unit : '' }}</span>
            </template>
            <template #cell-keySpare="{ value }">
              {{ value == null ? '未登记' : value ? '是' : '否' }}
            </template>
            <template #cell-minStockQty="{ value }">
              <span class="font-mono">{{ value == null ? '未登记' : value }}</span>
            </template>
            <template #cell-u8InvCode="{ value }">
              <span class="font-mono">{{ value || '未登记' }}</span>
            </template>
          </DataTable>
          <p
            v-else
            role="status"
          >
            {{ page === 1 ? (isModel ? '本型号暂无 BOM 明细。' : '本设备暂无 BOM 明细。') : '本页已无记录。' }}
            <el-button
              v-if="page > 1"
              @click="page = 1"
            >
              返回第一页
            </el-button>
          </p>
        </PageList>
      </AssetReadState>
    </template>
  </section>
</template>

<style scoped>
.bom { min-width: 0; padding: 14px 16px; }
.bom header h2 { margin: 0; font: 700 18px/1.5 var(--font-heading); }
.bom p { margin: 8px 0; }
.scopes { margin-block: 12px; }
.scopes :deep(.el-button + .el-button) { margin-left: 0; }
.bom :deep(.page-list-heading) { flex-wrap: wrap; padding-block: 6px; }
.bom :deep(.page-list-toolbar) { color: var(--c-text-2); font-size: 13px; overflow-wrap: anywhere; min-width: 0; }
.bom :deep(.page-list-title) { font: 700 15px/1.5 var(--font-heading); }
.bom :deep(.data-table) { min-width: 560px; table-layout: fixed; font-size: 13px; }
.bom :deep(.data-table td) { height: 42px; overflow-wrap: anywhere; }
.bom :deep(.data-table :is(td, th):nth-child(2)),
.bom :deep(.data-table :is(td, th):nth-child(4)) { text-align: right; }
.part-code { display: block; color: var(--c-text-2); }
</style>
