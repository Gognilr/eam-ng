<script setup lang="ts">
import { ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import { client, unwrap } from "@/api/client";
import { useAuthStore } from "@/app/stores/auth";
import { formatDateTime } from "@/utils/date-time";
import { pageSize, useInspectionRead } from "../inspection/requests";
import { detailRoute, formatState, states } from "./desk";

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();
const mine = route.name === "maint.work-order.mine";
const keyword = ref(String(route.query.keyword ?? ""));
const status = ref(String(route.query.status ?? ""));
const page = Math.max(1, Number.parseInt(String(route.query.page), 10) || 1);
const query = { mine, keyword: keyword.value, status: status.value || undefined, page, size: pageSize };
const { data, failure, busy, refresh } = useInspectionRead(() => query,
  (params, signal) => client.GET("/api/v1/maint/desk", { params: { query: params }, signal }).then(unwrap));
function search(next = 1) {
  const to = { name: route.name, query: { keyword: keyword.value.trim(), status: status.value, page: next } };
  if (router.resolve(to).fullPath === route.fullPath) refresh();
  else void router.replace(to);
}
</script>
<template>
  <section class="inspection-panel">
    <h1>{{ mine ? "我的工单" : "检修工单" }}</h1>
    <form
      class="inspection-line"
      @submit.prevent="search()"
    >
      <label>单号、设备、位号或现象 <input
        v-model="keyword"
        type="search"
      ></label>
      <label>阶段 <select v-model="status"><option value="">全部</option>
        <option
          v-for="(name, code) in states"
          :key="code"
          :value="code"
        >{{ name }}</option>
      </select></label>
      <button :disabled="busy">
        查询
      </button>
      <RouterLink
        v-if="auth.can('maint:wo:create') && router.hasRoute('maint.work-order.form')"
        :to="{ name: 'maint.work-order.form' }"
      >
        新建报修
      </RouterLink>
    </form>
    <p
      v-if="failure"
      role="alert"
    >
      {{ failure }}
    </p>
    <p
      v-else-if="busy"
      role="status"
    >
      正在核对范围…
    </p>
    <div
      v-else-if="data?.items?.length"
      class="scroll"
    >
      <table>
        <thead><tr><th>单号</th><th>阶段</th><th>设备 / 位号</th><th>现象</th><th>执行单位</th><th>响应截止</th><th>完成截止</th></tr></thead>
        <tbody>
          <tr
            v-for="r in data.items"
            :key="r.id"
          >
            <td>
              <RouterLink
                v-if="r.id"
                :to="{ ...detailRoute(r.id), query: { ...route.query, mine: mine ? '1' : undefined } }"
              >
                {{ r.docNo }}
              </RouterLink>
            </td>
            <td>{{ formatState(r.status) }}</td><td>{{ r.equipmentCode }} / {{ r.tagNo }}</td><td class="wrap">
              {{ r.symptom }}
            </td>
            <td>{{ r.unit ?? "待派" }}</td><td>
              {{ formatDateTime(r.responseDueAt) }} <strong
                v-if="r.responseOverdue"
                role="alert"
              >响应超时</strong>
            </td>
            <td>{{ formatDateTime(r.finishDueAt) }}</td>
          </tr>
        </tbody>
      </table>
    </div>
    <p v-else>
      当前范围内暂无匹配工单。
    </p>
    <div
      v-if="data"
      class="inspection-line"
    >
      <button
        :disabled="page <= 1"
        @click="search(page - 1)"
      >
        上一页
      </button>
      第 {{ page }} 页 · 共 {{ data.total }} 单
      <button
        :disabled="page * pageSize >= (data.total ?? 0)"
        @click="search(page + 1)"
      >
        下一页
      </button>
    </div>
  </section>
</template>
