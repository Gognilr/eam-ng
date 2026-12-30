<script setup lang="ts">
import { computed, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import PageList from "@/components/PageList/PageList.vue";
import { inspection, type RecordQuery } from "@/api/inspection";
import { formatDateTime } from "@/utils/date-time";
import {
  factoryDayRange,
  levelLabel,
  readingName,
  readingValue,
  unconfirmed,
} from "../execution-facts";
import { queryPage, queryText } from "../navigation";
import { pageSize, useInspectionRead } from "../requests";

const route = useRoute();
const router = useRouter();
const first = ref(queryText(route.query, "from"));
const last = ref(queryText(route.query, "to"));
const validation = ref("");
const page = computed(() => queryPage(route.query));
const records = useInspectionRead((): RecordQuery | undefined => {
  const range = factoryDayRange(queryText(route.query, "from"), queryText(route.query, "to"));
  if (range) return { ...range, page: page.value, size: pageSize };
}, inspection.records);

function apply() {
  if (!factoryDayRange(first.value, last.value)) {
    validation.value = "请填写有效的起止日期，起日不能晚于止日。";
    return;
  }
  validation.value = "";
  const next = { from: first.value, to: last.value };
  if (
    queryText(route.query, "from") === next.from &&
    queryText(route.query, "to") === next.to &&
    page.value === 1
  ) {
    records.refresh();
    return;
  }
  void router.replace({ query: next });
}
</script>

<template>
  <PageList
    title="巡检记录"
    :page="page"
    :page-size="pageSize"
    :total="records.data.value?.total ?? 0"
    @page-change="router.replace({ query: { ...route.query, page: $event } })"
  >
    <template #filters>
      <form
        class="inspection-line"
        @submit.prevent="apply"
      >
        <label>采集日期从
          <input
            v-model="first"
            required
            type="date"
          ></label>
        <label>至
          <input
            v-model="last"
            required
            type="date"
            :min="first || undefined"
          ></label>
        <button type="submit">
          查询记录
        </button>
        <span
          v-if="validation"
          role="alert"
        >{{ validation }}</span>
      </form>
    </template>
    <p
      v-if="records.busy.value"
      role="status"
    >
      正在读取巡检记录…
    </p>
    <p
      v-else-if="records.failure.value"
      role="alert"
    >
      {{ records.failure.value }}
      <button
        type="button"
        @click="records.refresh"
      >
        重试
      </button>
    </p>
    <p v-else-if="!records.data.value">
      请选择采集日期范围。
    </p>
    <p v-else-if="!records.data.value.items?.length">
      该时段没有可见巡检记录。
    </p>
    <div
      v-else
      class="inspection-table"
    >
      <table>
        <thead>
          <tr>
            <th scope="col">
              检查项与测点编码
            </th>
            <th scope="col">
              现场采集
            </th>
            <th scope="col">
              服务器接收
            </th>
            <th scope="col">
              记录值
            </th>
            <th scope="col">
              原判
            </th>
          </tr>
        </thead>
        <tbody>
          <tr
            v-for="reading in records.data.value.items"
            :key="reading.id"
          >
            <td>
              <RouterLink
                v-if="reading.id"
                :to="{
                  name: 'inspection.record.detail',
                  params: { recordId: reading.id },
                  query: route.query,
                }"
              >
                {{ readingName(undefined, reading) }}
              </RouterLink>
              <span v-else>{{ readingName(undefined, reading) }}</span>
            </td>
            <td :title="reading.recordAt">
              {{ formatDateTime(reading.recordAt, unconfirmed) }}
            </td>
            <td :title="reading.receivedAt">
              {{ formatDateTime(reading.receivedAt, unconfirmed) }}
            </td>
            <td>{{ readingValue(reading) }}</td>
            <td>
              {{ levelLabel(reading.level) }}<span v-if="reading.timeSuspect"> · 时钟存疑</span>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </PageList>
</template>
