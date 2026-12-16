<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useRoute } from "vue-router";
import { localRegisteredRoute } from "@/app/router";
import { useQuery } from "@tanstack/vue-query";
import { assetPageSize, getEquipment, getEquipmentTimeline } from "@/api/asset";
import PageList from "@/components/PageList/PageList.vue";
import { formatDateTime } from "@/utils/date-time";
import AssetBack from "../components/AssetBack.vue";
import AssetReadState from "../components/AssetReadState.vue";
import EquipmentState from "../components/EquipmentState.vue";
import ScrapDraft from "../components/ScrapDraft.vue";
import { currentTag, useAssetAccess } from "../presentation";

const route = useRoute();
const id = computed(() => String(route.params.id ?? ""));
const allowed = useAssetAccess("equipment");
const page = ref(1);
watch(id, () => { page.value = 1; }, { flush: "sync" });
const detail = useQuery({
  queryKey: computed(() => ["asset", "equipment", id.value] as const),
  queryFn: ({ queryKey: [, , key] }) => getEquipment(key),
  enabled: computed(() => allowed.value && !!id.value),
  refetchOnMount: "always",
});
const record = computed(() => allowed.value && detail.isSuccess.value && !detail.isPaused.value
  && !detail.isFetching.value && detail.data.value?.id === id.value ? detail.data.value : undefined);
const history = useQuery({
  queryKey: computed(() => ["asset", "equipment", id.value, "timeline", page.value] as const),
  queryFn: ({ queryKey: [, , key, , current] }) => getEquipmentTimeline(key, current),
  enabled: computed(() => !!record.value),
  staleTime: 0,
});
const events = computed(() => record.value && history.isSuccess.value && !history.isPaused.value
  && history.data.value?.page === page.value ? history.data.value : undefined);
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
    <AssetReadState
      :allowed="allowed"
      :loading="detail.isFetching.value"
      :paused="detail.isPaused.value"
      :error="detail.error.value"
      @retry="detail.refetch()"
    >
      <template v-if="record">
        <article class="panel nameplate">
          <header class="tool-heading">
            <h2>
              <span class="font-mono">{{ currentTag(record) }}</span>
              {{ record.name || '未提供名称' }}
            </h2>
            <EquipmentState
              :usage="record.useStatus"
              :technical="record.techStatus"
            />
          </header>
          <dl>
            <div>
              <dt>设备编码</dt><dd>{{ record.equipCode || '未提供' }}</dd>
            </div>
            <div>
              <dt>当前位号</dt><dd>{{ currentTag(record) }}</dd>
            </div>
            <div v-if="!record.locationId && record.tagNo">
              <dt>历史位号（非当前）</dt><dd>{{ record.tagNo }}</dd>
            </div>
            <div>
              <dt>出厂编号</dt><dd>{{ record.serialNo || '未提供' }}</dd>
            </div>
            <div>
              <dt>财务资产编号</dt><dd>{{ record.finAssetNo || '未提供' }}</dd>
            </div>
            <div>
              <dt>专业编码</dt><dd>{{ record.specialtyCode || '未提供' }}</dd>
            </div>
            <div>
              <dt>资产域编码</dt><dd>{{ record.domainCode || '未提供' }}</dd>
            </div>
            <div>
              <dt>关键性</dt><dd>{{ record.criticality || '未评定' }}</dd>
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
          <ScrapDraft
            :key="record.id + ':' + record.version"
            :equipment="record"
            @refresh="detail.refetch()"
          />
        </article>
        <PageList
          title="设备履历"
          heading-level="h2"
          :page="page"
          :page-size="assetPageSize"
          :total="events?.total ?? 0"
          @page-change="page = $event"
        >
          <AssetReadState
            :allowed="allowed"
            :loading="history.isFetching.value"
            :paused="history.isPaused.value"
            :error="history.error.value"
            @retry="history.refetch()"
          >
            <ol v-if="events?.items?.length">
              <li
                v-for="event in events.items"
                :key="event.id"
              >
                <span class="font-mono">{{ formatDateTime(event.occurredAt) }}</span>
                <div>
                  <strong>{{ event.title || '履历记录' }}</strong>
                  <p v-if="event.description">
                    {{ event.description }}
                  </p>
                  <p
                    v-if="event.locationId"
                    class="font-mono"
                  >
                    当时位置标识：{{ event.locationId }}
                  </p>
                  <router-link
                    v-if="event.sourceDocType === 'EQUIP_CHANGE' && event.sourceDocId && localRegisteredRoute('/asset/changes/' + event.sourceDocId)"
                    :to="'/asset/changes/' + event.sourceDocId"
                  >
                    查看变动申请 {{ event.sourceDocNo }}
                  </router-link>
                  <p v-else-if="event.sourceDocNo">
                    来源单号：<span class="font-mono">{{ event.sourceDocNo }}</span>
                  </p>
                  <p
                    v-if="event.voided"
                    class="tool-error"
                  >
                    已作废：{{ event.voidReason || '原因未提供' }}
                  </p>
                </div>
              </li>
            </ol>
            <p
              v-else
              role="status"
            >
              该设备暂无可查看的履历，当前档案不代表历史安装情况。
            </p>
          </AssetReadState>
        </PageList>
      </template>
      <p
        v-else
        role="alert"
      >
        未取得匹配的设备档案，请返回后重新选择。
      </p>
    </AssetReadState>
  </section>
</template>

<style scoped>
.nameplate { padding: 18px; }
.nameplate h2 { margin: 0; font: 700 22px/1.4 var(--font-heading); overflow-wrap: anywhere; }
.nameplate h2 span { margin-right: 12px; }
dl { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 210px), 1fr)); gap: 16px; margin: 16px 0 0; padding-top: 16px; border-top: 1px solid var(--c-line); }
dt { color: var(--c-text-2); font-size: 12px; }
dd { margin: 4px 0 0; font-family: var(--font-mono); overflow-wrap: anywhere; }
ol { list-style: none; margin: 0; padding: 0; }
li { display: flex; flex-wrap: wrap; justify-content: flex-start; gap: 6px 24px; padding: 12px 0; border-bottom: 1px solid var(--c-line); overflow-wrap: anywhere; }
li p { margin: 4px 0; }
</style>
