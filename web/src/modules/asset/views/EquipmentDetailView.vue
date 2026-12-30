<script setup lang="ts">
import EquipmentDocuments from "@/modules/knowledge/EquipmentDocuments.vue";
import WorkOrders from "@/modules/maint/WorkOrders.vue";
import EquipmentReplacement from "../components/EquipmentReplacement.vue";
import EquipmentApplication from "../components/EquipmentApplication.vue";
import { computed, shallowRef, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { useQuery, useQueryClient } from "@tanstack/vue-query";
import { getEquipment } from "@/api/asset";
import { ApiError, httpStatus } from "@/api/problem";
import type { components } from "@/api/generated/schema";
import type { AssessmentResult } from "@/api/equipment-technical-assessment";
import EquipmentManualUseStatus from "../components/EquipmentManualUseStatus.vue";
import EquipmentTechnicalAssessment from "../components/EquipmentTechnicalAssessment.vue";
import EquipmentBasicsEdit from "../components/EquipmentBasicsEdit.vue";
import EquipmentCriticalityHistory from "../components/EquipmentCriticalityHistory.vue";
import EquipmentParameters from "../components/EquipmentParameters.vue";
import EquipmentArchiveReference from "../components/EquipmentArchiveReference.vue";
import { getEquipmentInstallations } from "@/api/equipment-history";
import ForecastPanel from "@/modules/pm/ForecastPanel.vue";
import { useAuthStore } from "@/app/stores/auth";
import { formatDateTime } from "@/utils/date-time";
import AssetBack from "../components/AssetBack.vue";
import AssetLabelButton from "../components/AssetLabelButton.vue";
import { labelTarget } from "../use-label-batch";
import AssetReadState from "../components/AssetReadState.vue";
import EquipmentBom from "../components/EquipmentBom.vue";
import EquipmentHistory from "../components/EquipmentHistory.vue";
import EquipmentState from "../components/EquipmentState.vue";
import ChangeDraft from "../components/ChangeDraft.vue";
import ScrapDraft from "../components/ScrapDraft.vue";
import SpecialRegistrationCard from "../components/SpecialRegistrationCard.vue";
import { assetUuid, belongsTo, installationState } from "../history-display";
import { assetLists, currentTag, useAssetAccess } from "../presentation";

const route = useRoute();
const auth = useAuthStore();
const router = useRouter();
const cache = useQueryClient();
const id = computed(() => assetUuid(route.params.id) ?? "");
const allowed = useAssetAccess("equipment");
const allowLocation = computed(() => allowed.value && auth.can("asset:location:view"));
const installationId = computed(() => assetUuid(route.query.installationId));
const references = ["classId", "modelId", "manufacturerId"] as const;
// 同一实物换账号或刷新授权快照后，先重读父档案，再按新回执读取目录。
const revision = shallowRef(0);
watch(() => auth.user, () => { revision.value++; }, { deep: true, flush: "sync" });
const detailKey = computed(() => ["asset", "equipment", id.value, auth.user?.id, revision.value] as const);
const linkProblem = computed(() => {
  if (route.query.installationId === undefined) return undefined;
  if (!installationId.value) return "安装记录链接无效，请返回后重新选择。";
  if (!allowLocation.value) return "当前账号没有查看安装记录的权限。";
  return undefined;
});
const detail = useQuery({
  queryKey: detailKey,
  queryFn: ({ queryKey: [, , key], signal }) => getEquipment(key, signal),
  enabled: computed(() => allowed.value && !!id.value && !linkProblem.value),
  staleTime: 0,
});
const record = computed(() => allowed.value && !linkProblem.value && detail.isSuccess.value && !detail.isPaused.value
  && !detail.isFetching.value && detail.data.value?.id === id.value ? detail.data.value : undefined);

// 20 W03：按实物和安装记录精确定位。所选记录可能不在第一页；独立于下方分页，不回退到现装设备。
const locate = computed(() => !!record.value && allowLocation.value && !!installationId.value);
const label = computed(() => record.value && !installationId.value ? labelTarget("equipment", record.value) : undefined);
const installation = useQuery({
  queryKey: computed(() => ["asset", "equipment", id.value, "selection", installationId.value, auth.user?.id, revision.value] as const),
  queryFn: ({ queryKey: [, , key, , selected] }) => getEquipmentInstallations(key, 1, selected),
  enabled: locate,
  staleTime: 0,
});
const selected = computed(() => {
  if (!locate.value || !installation.isSuccess.value || installation.isPaused.value || installation.isFetching.value) return undefined;
  const data = installation.data.value;
  const row = data?.items?.[0];
  if (data?.page === 1 && data.total === 1 && data.items?.length === 1
    && row && row.id === installationId.value && belongsTo(row, id.value)) return row;
  return undefined;
});
const mayLeaveUnavailableHistory = computed(() => {
  // 当前实物和精确历史是两次授权；只在前者有新鲜响应，后者明确不可见时提示离开历史。
  if (!record.value || !locate.value || installation.isFetching.value || installation.isPaused.value) return false;
  const failure = installation.error.value;
  if (failure instanceof ApiError && (failure.status === httpStatus.forbidden || failure.status === httpStatus.notFound)) return true;
  const data = installation.data.value;
  return installation.isSuccess.value && data?.page === 1 && data.total === 0
    && Array.isArray(data.items) && data.items.length === 0;
});
watch([id, installationId], ([current, installationKey], [previous, previousInstallation]) => {
  if (current && current === previous && previousInstallation && !installationKey
    && route.query.installationId === undefined && allowed.value) {
    // 进入当前档案不能复用历史页面读到的旧动作或授权状态。
    void detail.refetch();
  }
});
const lastBasics = shallowRef<{ id: string; actor: string; version: number }>();
const shownSavedVersion = computed(() => {
  const saved = lastBasics.value;
  const current = record.value;
  return !installationId.value && saved && current && saved.actor === assetUuid(auth.user?.id)
    && saved.id === current.id && saved.version === current.version
    ? saved.version : undefined;
});
function showVerifiedBasics(archive: components["schemas"]["EquipmentArchiveRef"]) {
  const before = record.value;
  const operator = assetUuid(auth.user?.id);
  if (!before?.id || !operator || installationId.value || before.id !== archive.id || archive.version == null
    || before.version == null || archive.version <= before.version) return;
  // 编辑组件已经通过同一实物 GET 核对保存回执，不再触发第二次读回。
  lastBasics.value = { id: before.id, actor: operator, version: archive.version };
  cache.setQueryData(detailKey.value, archive);
  void cache.invalidateQueries({ queryKey: ["asset", "list", "equipment"], refetchType: "none" });
  void cache.invalidateQueries({ queryKey: ["search"], refetchType: "none" });
}
const assessmentNotice = shallowRef<{ id: string; actor: string; state: AssessmentResult["state"]; text: string }>();
const shownAssessment = computed(() => {
  const note = assessmentNotice.value;
  return !installationId.value && record.value?.id === note?.id && assetUuid(auth.user?.id) === note?.actor
    ? note : undefined;
});
function assessmentSettled(result: AssessmentResult, kind: "technical" | "use" = "technical"): void {
  const before = record.value;
  const actor = assetUuid(auth.user?.id);
  if (!before?.id || !actor || installationId.value || before.useStatus === "SCRAPPED") return;
  if (result.state === "verified" && result.archive.id === before.id) {
    assessmentNotice.value = { id: before.id, actor, state: "verified", text: kind === "use" ? "已调整并核对使用状态，技术状况未改变。": "已评定并核对设备档案，使用状态未改变。" };
    cache.setQueryData(detailKey.value, result.archive);
    void cache.invalidateQueries({ queryKey: ["asset", "list", "equipment"], refetchType: "none" });
  } else if (result.state === "unverified") {
    assessmentNotice.value = { id: before.id, actor, state: "unverified", text: result.message };
    void detail.refetch();
  }
  void cache.invalidateQueries({ queryKey: ["asset", "equipment", before.id, "timeline"] });
}
function retry() {
  if (locate.value && installation.error.value) void installation.refetch();
  else void detail.refetch();
}
</script>

<template>
  <section
    class="tool-page"
    data-page-code="asset.equipment.detail"
  >
    <header class="tool-heading">
      <h1 class="page-heading">
        设备档案
      </h1>
      <AssetBack kind="equipment" />
    </header>
    <p
      v-if="allowed && linkProblem"
      role="alert"
    >
      {{ linkProblem }}
      <router-link
        v-if="id"
        replace
        :to="assetLists.equipment.path + '/' + id"
      >
        仅查看该实物档案
      </router-link>
    </p>
    <p
      v-else-if="mayLeaveUnavailableHistory"
      role="alert"
    >
      未找到匹配的安装记录。记录不存在或已不在可查看的范围内。
      <router-link
        data-open-current-equipment
        replace
        :to="assetLists.equipment.path + '/' + id"
      >
        仅查看该实物档案
      </router-link>
    </p>
    <AssetReadState
      v-else
      :allowed="allowed"
      :loading="detail.isFetching.value || (locate && (installation.isPending.value || installation.isFetching.value))"
      :paused="detail.isPaused.value || (locate && installation.isPaused.value)"
      :error="detail.error.value || (locate && installation.error.value)"
      @retry="retry"
    >
      <p
        v-if="!record"
        role="alert"
      >
        未取得匹配的设备档案，请返回后重新选择。
      </p>
      <p
        v-else-if="installationId && !selected"
        role="alert"
      >
        未找到匹配的安装记录，可能已不在可查看的范围内。请返回台账重新选择。
      </p>
      <template v-else>
        <section
          v-if="selected"
          class="panel selection"
          data-selected-installation
          aria-label="所选安装记录"
        >
          <header class="tool-heading">
            <h2>
              {{ installationState(selected, record.locationId) }}
              <span class="font-mono">{{ selected.tagNo || '未提供位号' }}</span>
            </h2>
            <router-link :to="{ path: assetLists.equipment.path, query: { locationId: selected.locationId } }">
              查看该位置及下级现装设备
            </router-link>
          </header>
          <div class="installation-facts">
            <span>实物编码 <strong class="font-mono">{{ record.equipCode || '未提供' }}</strong></span>
            <span>安装 <span class="font-mono">{{ formatDateTime(selected.installedAt) }}</span></span>
            <span v-if="selected.removedAt">拆下 <span class="font-mono">{{ formatDateTime(selected.removedAt) }}</span></span>
          </div>
          <p class="page-note">
            位号按该位置当前登记显示。下方是同一实物的当前档案，不是安装时的状态快照。
          </p>
        </section>
        <article class="panel nameplate">
          <header class="tool-heading">
            <h2>
              <span class="font-mono">{{ currentTag(record) }}</span>
              {{ record.name || '未提供名称' }}
            </h2>
            <div class="tool-toolbar">
              <router-link
                v-if="!installationId"
                :to="{ name: 'asset.run-event.list', params: { id } }"
              >
                运行记录
              </router-link>
              <span class="caption">当前状态</span>
              <EquipmentState
                :usage="record.useStatus"
                :technical="record.techStatus"
              />
              <AssetLabelButton
                v-if="label"
                single
                kind="equipment"
                :items="[label]"
              />
              <EquipmentManualUseStatus
                :key="record.id + ':manual-use-status'"
                :equipment="record"
                :historical="Boolean(installationId)"
                @settled="assessmentSettled($event, 'use')"
              />
              <EquipmentTechnicalAssessment
                :key="record.id + ':technical-assessment'"
                :equipment="record"
                :historical="Boolean(installationId)"
                @settled="assessmentSettled"
              />
              <EquipmentReplacement
                v-if="!installationId && record.locationId && record.useStatus !== 'SCRAPPED' && allowLocation && auth.can('asset:change:view') && auth.can('asset:change:apply')"
                :key="record.id + '/' + record.version"
                :equipment="record"
              />
              <EquipmentApplication
                v-if="!installationId && record.useStatus !== 'SCRAPPED'"
                :equipment="record"
                @verified="showVerifiedBasics"
              />
              <EquipmentBasicsEdit
                v-if="!installationId && record.useStatus !== 'SCRAPPED'"
                :key="record.id + ':basics-edit'"
                :equipment="record"
                @verified="showVerifiedBasics"
              />
            </div>
          </header>
          <p
            v-if="shownSavedVersion !== undefined"
            role="status"
          >
            已保存并核对档案版本 {{ shownSavedVersion }}。
          </p>
          <p
            v-if="shownAssessment"
            :role="shownAssessment.state === 'verified' ? 'status' : 'alert'"
          >
            {{ shownAssessment.text }}
          </p>
          <dl aria-label="设备铭牌">
            <div>
              <dt>设备编码</dt><dd>{{ record.equipCode || '未提供' }}</dd>
            </div>
            <div>
              <dt>当前位号</dt><dd>{{ currentTag(record) }}</dd>
            </div>
            <div v-if="!record.locationId && record.tagNo">
              <dt>历史位号（非当前）</dt><dd>{{ record.tagNo }}</dd>
            </div>
            <EquipmentArchiveReference
              v-for="field in references"
              :key="[revision, id, record.version, field, record[field]].join('/')"
              :field="field"
              :equipment="record"
            />
            <div>
              <dt>出厂编号</dt><dd>{{ record.serialNo || '未提供' }}</dd>
            </div>
            <div>
              <dt>设计位号</dt><dd>{{ record.designTagNo || '未提供' }}</dd>
            </div>
            <div>
              <dt>财务资产编号</dt><dd>{{ record.finAssetNo || '未提供' }}</dd>
            </div>
            <div>
              <dt>当前关键性</dt><dd>{{ record.criticality || '未提供' }}</dd>
            </div>
            <div>
              <dt>特种设备</dt><dd>{{ record.specialEquipment == null ? '未提供' : record.specialEquipment ? '是' : '否' }}</dd>
            </div>
            <div>
              <dt>制造日期</dt><dd>{{ record.manufactureDate || '未提供' }}</dd>
            </div>
            <div>
              <dt>投用日期</dt><dd>{{ record.commissionDate || '未提供' }}</dd>
            </div>
          </dl>
          <dl aria-label="补充档案资料">
            <div>
              <dt>资产分类编码</dt><dd>{{ record.assetCategoryCode || '未提供' }}</dd>
            </div>
            <div>
              <dt>动密封点数</dt><dd>{{ record.dynamicSealCount ?? '未提供' }}</dd>
            </div>
            <div>
              <dt>静密封点数</dt><dd>{{ record.staticSealCount ?? '未提供' }}</dd>
            </div>
            <div>
              <dt>专业编码</dt><dd>{{ record.specialtyCode || '未提供' }}</dd>
            </div>
            <div>
              <dt>资产域编码</dt><dd>{{ record.domainCode || '未提供' }}</dd>
            </div>
            <div>
              <dt>档案版本</dt><dd>{{ record.version ?? '未提供' }}</dd>
            </div>
            <div>
              <dt>档案更新</dt><dd>{{ formatDateTime(record.updatedAt, '未提供') }}</dd>
            </div>
          </dl>
          <p
            v-if="record.usageBlocked"
            class="tool-error"
          >
            使用受限：{{ record.usageBlockReason || '请核对设备登记信息' }}
          </p>
          <ChangeDraft
            v-if="!selected && record.useStatus !== 'SCRAPPED'"
            :key="record.id + ':change:' + record.version"
            :equipment="record"
          />
          <ScrapDraft
            v-if="!selected"
            :key="record.id + ':' + record.version"
            :equipment="record"
            @refresh="detail.refetch()"
          />
        </article>
        <EquipmentCriticalityHistory
          v-if="auth.can('asset:criticality:edit') && assetUuid(auth.user?.id)"
          :key="[revision, id, installationId, record.version].join('/')"
          :equipment-id="id"
          :revision="revision"
          :version="record.version"
          :historical="!!selected"
        />
        <ForecastPanel
          v-if="id && auth.can('pm:forecast:view') && auth.can('inspection:record:view') && auth.can('asset:equipment:view')"
          :key="[revision, id, installationId, record.version].join('/forecast/')"
          :equipment="id"
          :installation="installationId || undefined"
        />
        <EquipmentDocuments
          v-if="id && router.hasRoute('knowledge.document.detail')"
          :key="revision + id"
          :equipment-id="id"
        />
        <EquipmentParameters
          :archive="{ id, version: record.version, attrVersionId: record.attrVersionId, revision }"
          @refresh="detail.refetch()"
        />
        <WorkOrders
          v-if="id && allowLocation && auth.can('maint:wo:view')"
          :key="id + '/' + installationId"
          :equipment-id="id"
          :installation-id="installationId"
        />
        <SpecialRegistrationCard
          v-if="record.specialEquipment === true && auth.can('asset:equipment:edit')"
          :key="id + ':' + record.version"
          :equipment-id="id"
          :version="selected ? undefined : record.version"
          :kind="record.seKindCode"
          @saved="detail.refetch()"
        />
        <EquipmentBom
          :key="record.id + ':' + (record.modelId ?? '') + ':' + record.version"
          :equipment="record"
          :selected-installation="!!selected"
        />
        <EquipmentHistory
          :key="id"
          :equipment-id="id"
          :current-location-id="record.locationId"
          :selected="selected"
          :allow-location="allowLocation"
        />
      </template>
    </AssetReadState>
  </section>
</template>

<style scoped>
.selection, .nameplate { padding: 16px 18px; overflow-wrap: anywhere; }
.selection { background: var(--c-ink-bg); }
.selection h2 { margin: 0; font-size: 16px; color: var(--c-ink); }
.selection h2 span { margin-left: 10px; font-size: 18px; }
.selection .page-note, .caption { color: var(--c-text-2); font-size: 13px; }
.installation-facts { display: flex; flex-wrap: wrap; gap: 6px 24px; margin-top: 8px; }
.nameplate h2 { margin: 0; font: 700 22px/1.4 var(--font-heading); }
.nameplate h2 span { margin-right: 12px; }
dl { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 156px), 1fr)); gap: 12px 16px; margin: 14px 0 0; padding-top: 14px; border-top: 1px solid var(--c-line); }
dt { color: var(--c-text-2); font-size: 12px; }
dd { margin: 3px 0 0; font-family: var(--font-mono); }
dl:first-of-type > div:first-child dd { font-weight: 700; }
@media (max-width: 540px) {
  dl { grid-template-columns: repeat(2, minmax(0, 1fr)); }
}
</style>
