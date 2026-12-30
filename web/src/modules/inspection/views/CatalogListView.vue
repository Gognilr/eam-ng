<script setup lang="ts">
import { computed, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import PageList from "@/components/PageList/PageList.vue";
import { inspection, type Catalog, type InspectionSchema as S } from "@/api/inspection";
import { layers } from "../labels";
import { queryFlag, queryPage, queryText } from "../navigation";
import { pageSize, useInspectionRead } from "../requests";

const route = useRoute();
const router = useRouter();
const tabs = { routes: "巡检路线", checkpoints: "打卡点", "obj-groups": "点检对象组" };
const kind = computed<Catalog>(() => {
  const tab = queryText(route.query, "tab");
  return tab === "checkpoints" || tab === "obj-groups" ? tab : "routes";
});
const search = ref(queryText(route.query, "q"));
const enabled = ref(queryText(route.query, "enabled"));
const page = computed(() => queryPage(route.query));
const { data, failure, busy, refresh } = useInspectionRead(
  () => ({
    kind: kind.value,
    q: queryText(route.query, "q") || undefined,
    enabled: queryFlag(route.query, "enabled"),
    page: page.value,
    size: pageSize,
  }),
  async (
    { kind, ...query },
    signal,
  ): Promise<
    S["PageResultRouteView"] | S["PageResultCheckpointView"] | S["PageResultGroupView"]
  > =>
    kind === "routes"
      ? inspection.routes(query, signal)
      : kind === "checkpoints"
        ? inspection.checkpoints(query, signal)
        : inspection.groups(query, signal),
);
const base = computed(() => "/inspection/" + kind.value);

function applyFilters() {
  void router.replace({
    query: {
      tab: kind.value,
      q: search.value.trim() || undefined,
      enabled: enabled.value || undefined,
    },
  });
}

function changeTab(tab: Catalog) {
  search.value = enabled.value = "";
  void router.replace({ query: { tab } });
}
</script>

<template>
  <PageList
    :title="tabs[kind]"
    :page="page"
    :page-size="pageSize"
    :total="data?.total ?? 0"
    @page-change="router.replace({ query: { ...route.query, page: $event } })"
  >
    <template #toolbar>
      <RouterLink :to="{ path: base + '/new', query: route.query }">
        新增{{ tabs[kind] }}
      </RouterLink>
    </template>
    <template #filters>
      <div class="inspection-stack">
        <nav
          class="inspection-line"
          aria-label="巡检路线设置"
        >
          <button
            v-for="(name, tab) in tabs"
            :key="tab"
            type="button"
            :aria-pressed="tab === kind"
            @click="changeTab(tab)"
          >
            {{ name }}
          </button>
        </nav>
        <form
          class="inspection-line"
          @submit.prevent="applyFilters"
        >
          <label>编码或名称 <input v-model="search"></label>
          <label>状态
            <select v-model="enabled">
              <option value="">全部</option>
              <option value="yes">启用</option>
              <option value="no">停用</option>
            </select>
          </label>
          <button type="submit">
            查询
          </button>
        </form>
      </div>
    </template>
    <p
      v-if="busy"
      role="status"
    >
      正在读取{{ tabs[kind] }}…
    </p>
    <p
      v-else-if="failure"
      role="alert"
    >
      {{ failure }}
      <button
        type="button"
        @click="refresh"
      >
        重试
      </button>
    </p>
    <p v-else-if="!data?.items?.length">
      当前条件没有{{ tabs[kind] }}。
    </p>
    <div
      v-else
      class="inspection-table"
    >
      <table>
        <thead>
          <tr>
            <th scope="col">
              编码
            </th>
            <th scope="col">
              名称
            </th>
            <th scope="col">
              {{ kind === "checkpoints" ? "位置 / NFC" : "巡检层次" }}
            </th>
            <th scope="col">
              启用状态
            </th>
            <th scope="col">
              版本
            </th>
          </tr>
        </thead>
        <tbody>
          <tr
            v-for="row in data.items"
            :key="row.id"
          >
            <td>{{ row.code }}</td>
            <td>
              <RouterLink
                v-if="row.id"
                :to="{ path: base + '/' + row.id, query: route.query }"
              >
                {{ row.name }}
              </RouterLink>
            </td>
            <td v-if="'bound' in row">
              {{ row.locationName }} / {{ row.bound ? "已绑定" : "待绑定" }}
            </td>
            <td v-else>
              {{ "layer" in row && row.layer ? layers[row.layer] : "—" }}
            </td>
            <td>{{ row.enabled ? "启用" : "停用" }}</td>
            <td>{{ row.version ?? "—" }}</td>
          </tr>
        </tbody>
      </table>
    </div>
  </PageList>
</template>
