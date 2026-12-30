<script setup lang="ts">
import { computed, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import PageList from "@/components/PageList/PageList.vue";
import { inspection } from "@/api/inspection";
import ReferencePicker from "../components/ReferencePicker.vue";
import { frequencies } from "../labels";
import { queryFlag, queryPage, queryText } from "../navigation";
import { named, type Choice } from "../references";
import { pageSize, useInspectionRead } from "../requests";

const route = useRoute();
const router = useRouter();
const search = ref(queryText(route.query, "q"));
const enabled = ref(queryText(route.query, "enabled"));
const paused = ref(queryText(route.query, "paused"));
const unit = ref(named(queryText(route.query, "unit")));
const team = ref(named(queryText(route.query, "team")));
const org = ref<Choice>();
const post = ref(named(queryText(route.query, "post")));
const page = computed(() => queryPage(route.query));
const { data, failure, busy, refresh } = useInspectionRead(
  () => ({
    page: page.value,
    size: pageSize,
    q: queryText(route.query, "q") || undefined,
    enabled: queryFlag(route.query, "enabled"),
    paused: queryFlag(route.query, "paused"),
    unitId: queryText(route.query, "unit") || undefined,
    execOrgId: queryText(route.query, "team") || undefined,
    execPostId: queryText(route.query, "post") || undefined,
  }),
  inspection.plans,
);

function filter() {
  void router.replace({
    query: {
      q: search.value.trim() || undefined,
      enabled: enabled.value || undefined,
      paused: paused.value || undefined,
      unit: unit.value?.id,
      team: team.value?.id,
      post: post.value?.id,
    },
  });
}

function reset() {
  search.value = enabled.value = paused.value = "";
  unit.value = team.value = org.value = post.value = undefined;
  filter();
}
</script>

<template>
  <PageList
    title="巡检计划"
    :page="page"
    :page-size="pageSize"
    :total="data?.total ?? 0"
    @page-change="router.replace({ query: { ...route.query, page: $event } })"
  >
    <template #toolbar>
      <RouterLink :to="{ path: '/inspection/plans/new', query: route.query }">
        新增计划
      </RouterLink>
    </template>
    <template #filters>
      <form
        class="inspection-stack"
        @submit.prevent="filter"
      >
        <div class="inspection-line">
          <label>编码或名称 <input v-model="search"></label>
          <label>启用状态
            <select v-model="enabled">
              <option value="">全部</option>
              <option value="yes">启用</option>
              <option value="no">停用</option>
            </select>
          </label>
          <label>排程状态
            <select v-model="paused">
              <option value="">全部</option>
              <option value="yes">暂停</option>
              <option value="no">未暂停</option>
            </select>
          </label>
        </div>
        <details :open="!!(unit || team || post)">
          <summary>装置与执行分派</summary>
          <ReferencePicker
            kind="unit"
            caption="装置"
            :selected="unit"
            clearable
            @select="unit = $event"
            @clear="unit = undefined"
          />
          <ReferencePicker
            kind="team"
            caption="作业组"
            :selected="team"
            clearable
            @select="
              team = $event;
              post = undefined;
            "
            @clear="team = undefined"
          />
          <ReferencePicker
            kind="org"
            caption="岗位所属单位"
            :selected="org"
            @select="
              org = $event;
              post = undefined;
            "
          />
          <ReferencePicker
            v-if="org || post"
            kind="post"
            caption="岗位"
            :parent-id="org?.id"
            :selected="post"
            clearable
            @select="
              post = $event;
              team = undefined;
            "
            @clear="post = undefined"
          />
        </details>
        <div class="inspection-line">
          <button type="submit">
            查询
          </button>
          <button
            type="button"
            @click="reset"
          >
            重置
          </button>
        </div>
      </form>
    </template>
    <p
      v-if="busy"
      role="status"
    >
      正在读取巡检计划…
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
      当前条件没有巡检计划。
    </p>
    <div
      v-else
      class="inspection-table"
    >
      <table>
        <thead>
          <tr>
            <th scope="col">
              计划
            </th>
            <th scope="col">
              排程对象
            </th>
            <th scope="col">
              频次 / 时间窗
            </th>
            <th scope="col">
              状态
            </th>
            <th scope="col">
              未开始任务
            </th>
          </tr>
        </thead>
        <tbody>
          <tr
            v-for="row in data.items"
            :key="row.id"
          >
            <td>
              <RouterLink
                v-if="row.id"
                :to="{ path: '/inspection/plans/' + row.id, query: route.query }"
              >
                {{ row.definition?.code }} {{ row.definition?.name }}
              </RouterLink>
            </td>
            <td>{{ row.targetName ?? "—" }}</td>
            <td v-if="row.definition">
              {{ frequencies[row.definition.frequency.kind] }} /
              {{ row.definition.windowMinutes }} 分钟
            </td>
            <td v-else>
              —
            </td>
            <td>
              {{ row.definition?.enabled ? "启用" : "停用"
              }}<span v-if="row.paused"> · 单计划暂停</span><span v-if="row.unitPaused"> · 装置暂停</span>
            </td>
            <td>{{ row.pendingCount ?? "—" }}</td>
          </tr>
        </tbody>
      </table>
    </div>
  </PageList>
</template>
