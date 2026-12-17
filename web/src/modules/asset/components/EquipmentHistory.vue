<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { useQuery } from "@tanstack/vue-query";
import { assetPageSize, getEquipmentTimeline } from "@/api/asset";
import { getEquipmentInstallations } from "@/api/equipment-history";
import type { components } from "@/api/generated/schema";
import { localRegisteredRoute } from "@/app/router";
import PageList from "@/components/PageList/PageList.vue";
import { formatDateTime } from "@/utils/date-time";
import { assetUuid, belongsTo, eventLabel, eventLabels, installationState, statusChange, type Installation } from "../history-display";
import { assetLists, useAssetAccess } from "../presentation";
import AssetReadState from "./AssetReadState.vue";
import EquipmentEventVoid from "./EquipmentEventVoid.vue";

const props = defineProps<{
  equipmentId: string;
  currentLocationId?: string;
  selected?: Installation;
  allowLocation: boolean;
}>();
const allowed = useAssetAccess("equipment");
const allowChange = useAssetAccess("change");
const route = useRoute();
const router = useRouter();
type EventCriteria = { page: number; eventType?: string };
type HistoryCursor = { installationPage: number; events: EventCriteria };
const initialCursor: HistoryCursor = { installationPage: 1, events: { page: 1 } };
function historyPage(value: unknown): number | undefined {
  if (value === undefined) return 1;
  // 与设备台账的页码参数约束一致。
  return typeof value === "string" && /^[1-9]\d{0,8}$/.test(value) ? Number(value) : undefined;
}
const cursor = computed<HistoryCursor>(() => {
  const query = route.query;
  if (assetUuid(query.historyEquipment) !== props.equipmentId) return initialCursor;
  const installationPage = historyPage(query.historyInstallPage);
  const page = historyPage(query.historyEventPage);
  const eventType = query.historyEventType;
  if (!installationPage || !page || (eventType !== undefined
    && (typeof eventType !== "string" || !eventLabels.has(eventType)))) return initialCursor;
  return { installationPage, events: { page, eventType } };
});
const installationPage = computed(() => cursor.value.installationPage);
const eventCriteria = computed(() => cursor.value.events);
const eventPage = computed(() => eventCriteria.value.page);
const voidNotice = ref("");
watch([eventPage, () => eventCriteria.value.eventType], () => { voidNotice.value = ""; });
// B01 §3.4 / 18 跨页面返回：只记同一实物的浏览位置，AssetBack 回到原 URL 后重读服务端。
function replaceCursor(installation: number, events: EventCriteria): void {
  const id = assetUuid(props.equipmentId);
  if (!id) return;
  const keep = installation !== 1 || events.page !== 1 || !!events.eventType;
  void router.replace({
    path: route.path,
    hash: route.hash,
    query: {
      ...route.query,
      historyEquipment: keep ? id : undefined,
      historyInstallPage: installation === 1 ? undefined : String(installation),
      historyEventPage: events.page === 1 ? undefined : String(events.page),
      historyEventType: events.eventType,
    },
  });
}
function changeInstallationPage(page: number): void {
  if (allowed.value && props.allowLocation) replaceCursor(page, eventCriteria.value);
}
function changeEventType(event: Event): void {
  const eventType = (event.target as HTMLSelectElement).value;
  if (!allowed.value || (eventType && !eventLabels.has(eventType))) return;
  // 类型和页码一次更新，不先按旧页或旧类型请求。
  replaceCursor(installationPage.value, { page: 1, eventType: eventType || undefined });
}
function changeEventPage(page: number): void {
  if (allowed.value) replaceCursor(installationPage.value, { ...eventCriteria.value, page });
}
const installations = useQuery({
  queryKey: computed(() => ["asset", "equipment", props.equipmentId, "installations", installationPage.value] as const),
  queryFn: async ({ queryKey: [, , key, , page] }) => {
    const data = await getEquipmentInstallations(key, page);
    if (data.page !== page || !data.items?.every((item) => belongsTo(item, key))) {
      throw new Error("安装记录与当前实物不匹配，请重新读取。");
    }
    return data;
  },
  enabled: computed(() => allowed.value && props.allowLocation),
  staleTime: 0,
});
const rows = computed(() => allowed.value && props.allowLocation && installations.isSuccess.value
  && !installations.isPaused.value && !installations.isFetching.value
  && installations.data.value?.page === installationPage.value ? installations.data.value : undefined);
const history = useQuery({
  queryKey: computed(() => ["asset", "equipment", props.equipmentId, "timeline", eventCriteria.value] as const),
  queryFn: async ({ queryKey: [, , key, , { page, eventType }], signal }) => {
    const data = await getEquipmentTimeline(key, page, eventType, signal);
    if (data.page !== page || !data.items?.every((event) =>
      (!event.equipmentId || event.equipmentId === key) && (!eventType || event.eventType === eventType))) {
      throw new Error("设备履历与当前实物或事件类型不匹配，请重新读取。");
    }
    return data;
  },
  enabled: allowed,
  staleTime: 0,
});
function rereadVoidedEvent(message: string): void {
  voidNotice.value = message;
  void history.refetch();
}
const events = computed(() => allowed.value && history.isSuccess.value && !history.isPaused.value
  && !history.isFetching.value && history.data.value?.page === eventPage.value ? history.data.value : undefined);

// 只用有权查看的安装位置作对照，不用当前设备位号补历史，也不逐条追查位置或来源单据。
const tags = computed(() => {
  const visible = new Map<string, string>();
  if (props.allowLocation) {
    for (const item of [props.selected, ...(rows.value?.items ?? [])]) {
      if (item?.locationId && item.tagNo) visible.set(item.locationId, item.tagNo);
    }
  }
  return visible;
});
function sourceLink(event: components["schemas"]["EquipmentEventRef"]) {
  const id = assetUuid(event.sourceDocId);
  if (allowChange.value && event.sourceDocType === "EQUIP_CHANGE" && id) {
    return localRegisteredRoute(assetLists.change.path + "/" + id);
  }
}
const timeline = computed(() => events.value?.items?.map((event) => ({
  event, label: eventLabel(event), transition: statusChange(event), link: sourceLink(event),
  tag: event.locationId && tags.value.get(event.locationId),
})));
</script>

<template>
  <div class="history-columns">
    <PageList
      title="安装记录"
      heading-level="h2"
      data-installations
      :page="installationPage"
      :page-size="assetPageSize"
      :total="rows?.total ?? 0"
      @page-change="changeInstallationPage"
    >
      <p
        v-if="!allowLocation"
        class="page-note"
      >
        当前账号没有查看安装记录的权限。设备履历仍可单独查看。
      </p>
      <AssetReadState
        v-else
        :allowed="allowed"
        :loading="installations.isFetching.value"
        :paused="installations.isPaused.value"
        :error="installations.error.value"
        @retry="installations.refetch()"
      >
        <template v-if="rows?.items?.length">
          <p class="legend">
            位号按位置档案当前登记显示。时间为北京时间。
          </p>
          <ol>
            <li
              v-for="row in rows.items"
              :key="row.id"
              :class="{ chosen: row.id === selected?.id }"
            >
              <div class="tool-toolbar">
                <strong class="font-mono">{{ row.tagNo || '未提供位号' }}</strong>
                <span>{{ installationState(row, currentLocationId) }}</span>
                <span
                  v-if="row.id === selected?.id"
                  class="marker"
                >已选</span>
                <router-link
                  v-else-if="row.removedAt"
                  :to="{ path: assetLists.equipment.path, query: { locationId: row.locationId } }"
                >
                  查看该位置及下级现装设备
                </router-link>
              </div>
              <div class="period">
                <span>安装 <span class="font-mono">{{ formatDateTime(row.installedAt) }}</span></span>
                <span v-if="row.removedAt">拆下 <span class="font-mono">{{ formatDateTime(row.removedAt) }}</span></span>
              </div>
            </li>
          </ol>
        </template>
        <p
          v-else
          role="status"
        >
          本页暂无可查看的安装记录，请返回台账核对设备。
          <el-button
            v-if="installationPage > 1"
            @click="changeInstallationPage(1)"
          >
            返回第一页
          </el-button>
        </p>
      </AssetReadState>
    </PageList>
    <PageList
      title="设备履历"
      heading-level="h2"
      data-equipment-events
      :page="eventPage"
      :page-size="assetPageSize"
      :total="events?.total ?? 0"
      @page-change="changeEventPage"
    >
      <template
        v-if="allowed"
        #filters
      >
        <label class="event-filter">
          事件类型
          <select
            aria-label="事件类型"
            :value="eventCriteria.eventType ?? ''"
            @change="changeEventType"
          >
            <option value="">全部可见事件</option>
            <option
              v-for="[value, label] in eventLabels"
              :key="value"
              :value="value"
            >
              {{ label }}
            </option>
          </select>
        </label>
      </template>
      <p
        v-if="voidNotice"
        role="status"
      >
        {{ voidNotice }}
      </p>
      <AssetReadState
        :allowed="allowed"
        :loading="history.isFetching.value"
        :paused="history.isPaused.value"
        :error="history.error.value"
        @retry="history.refetch()"
      >
        <template v-if="timeline?.length">
          <p class="legend">
            本台实物{{ eventCriteria.eventType ? "所选类型" : "的全部" }}可见履历，按发生时间倒序。
          </p>
          <ol class="timeline">
            <li
              v-for="{ event, label, transition, tag, link } in timeline"
              :key="event.id"
            >
              <div class="tool-toolbar">
                <strong>{{ label }}</strong>
                <span class="font-mono">{{ formatDateTime(event.occurredAt) }}</span>
                <span v-if="transition">{{ transition }}</span>
              </div>
              <p v-if="event.title && event.title !== label">
                {{ event.title }}
              </p>
              <p v-if="event.description">
                {{ event.description }}
              </p>
              <p v-if="tag">
                事发位置（现登记位号） <span class="font-mono">{{ tag }}</span>
              </p>
              <router-link
                v-if="link"
                :to="link"
              >
                查看变动申请 <span class="font-mono">{{ event.sourceDocNo }}</span>
              </router-link>
              <p v-else-if="event.sourceDocNo && event.sourceDocType !== 'EQUIP_CHANGE'">
                来源单号：<span class="font-mono">{{ event.sourceDocNo }}</span>
              </p>
              <p
                v-if="event.voided"
                class="tool-error"
              >
                已作废：{{ event.voidReason || '原因未提供' }}
              </p>
              <EquipmentEventVoid
                :equipment-id="equipmentId"
                :event="event"
                @readback="rereadVoidedEvent"
              />
            </li>
          </ol>
        </template>
        <p
          v-else
          role="status"
        >
          {{ eventCriteria.eventType ? "本页没有该类型的可见履历，可换一种类型查询。" : "本页暂无可查看的履历，请返回台账核对设备。" }}
          <el-button
            v-if="eventPage > 1"
            @click="changeEventPage(1)"
          >
            返回第一页
          </el-button>
        </p>
      </AssetReadState>
    </PageList>
  </div>
</template>

<style scoped>
.history-columns { display: grid; align-items: start; grid-template-columns: minmax(0, 5fr) minmax(0, 6fr); gap: 16px; }
.legend, .period { color: var(--c-text-2); font-size: 13px; }
.legend { margin: 0 0 8px; }
.event-filter { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; color: var(--c-text-2); font-size: 13px; }
.event-filter select { max-width: 100%; padding: 5px 9px; border: 1px solid var(--c-line-strong); border-radius: 3px; color: var(--c-text); background: var(--c-surface); }
.period { display: flex; flex-wrap: wrap; gap: 4px 18px; margin-top: 6px; }
ol { list-style: none; margin: 0; padding: 0; }
li { padding: 10px 0; overflow-wrap: anywhere; }
li + li { border-top: 1px solid var(--c-line); }
.chosen { margin: 0 -8px; padding-inline: 8px; background: var(--c-ink-bg); }
.marker { color: var(--c-ink); font-size: 12px; }
.timeline { position: relative; padding-left: 18px; }
.timeline::before { content: ""; position: absolute; top: 20px; bottom: 0; left: 4px; border-left: 1px solid var(--c-line-strong); }
.timeline li { position: relative; }
.timeline li::before { content: ""; position: absolute; top: 17px; left: -18px; width: 7px; height: 7px; background: var(--c-surface); border: 1px solid var(--c-text-2); border-radius: 50%; }
.timeline li p { margin: 4px 0; }
@media (max-width: 980px) { .history-columns { grid-template-columns: minmax(0, 1fr); } }
</style>
