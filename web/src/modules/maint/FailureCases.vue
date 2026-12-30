<script setup lang="ts">
import { ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { client, unwrap } from "@/api/client";
import { formatDateTime } from "@/utils/date-time";
import { pageSize, useInspectionRead, useInspectionWrite, validVersion } from "../inspection/requests";
import { detailRoute, type Schema } from "./desk";

const route = useRoute();
const router = useRouter();
const orderId = route.params.orderId ? String(route.params.orderId) : undefined;
const id = route.params.id ? String(route.params.id) : undefined;
const keyword = ref(String(route.query.keyword ?? ""));
const status = ref(String(route.query.status ?? ""));
const typical = ref(route.query.typical === "1");
const page = Math.max(1, Number.parseInt(String(route.query.page), 10) || 1);
const labels: Record<string, string> = { CANDIDATE: "候选", APPROVED: "已发布", ARCHIVED: "已归档" };
const actions: Record<string, string> = { approve: "审核发布", reject: "驳回归档", "set-typical": "调整典型标记" };
const params = { orderId, keyword: keyword.value, status: status.value || undefined, typical: typical.value, page, size: pageSize };
const list = useInspectionRead(() => id ? undefined : params, (query, signal) =>
  client.GET("/api/v1/maint/fault-cases", { signal, params: { query } }).then(unwrap));
const { data, busy, failure, refresh } = useInspectionRead(() => id, (key, signal) =>
  client.GET("/api/v1/maint/fault-cases/{id}", { signal, params: { path: { id: key } } }).then(unwrap));
const photo = ref<string>();
const image = useInspectionRead(() => photo.value, (fileId, signal) =>
  client.GET("/api/v1/maint/fault-cases/{id}/photos/{fileId}", { signal, params: { path: { id: id ?? "", fileId } } }).then(unwrap));
const save = useInspectionWrite();
const title = ref("");
const tags = ref("");
const comment = ref("");
const selected = ref("");
watch(data, v => {
  title.value = v?.row?.title ?? "";
  tags.value = v?.tags?.join("，") ?? "";
  comment.value = selected.value = "";
  photo.value = undefined;
});
function search(next = 1) {
  const to = { name: "maint.failure.list", query: { keyword: keyword.value.trim(), status: status.value, typical: typical.value ? "1" : "", page: next } };
  if (route.fullPath === router.resolve(to).fullPath) list.refresh();
  else void router.replace(to);
}
function act() {
  const action = selected.value;
  const row = data.value?.row;
  if (!id || row?.id !== id || !validVersion(row.version) || !data.value?.availableActions?.includes(action)) return;
  const body: Schema["CaseEdit"] = { version: row.version, comment: comment.value.trim() || undefined };
  if (action === "approve") {
    body.title = title.value.trim();
    body.tags = tags.value.split(/[,，]/).map(v => v.trim()).filter(Boolean);
  } else if (action === "set-typical") body.typical = !row.typical;
  void save.submit({ id, action, body }, (_, signal) => client.POST("/api/v1/maint/fault-cases/{id}/actions/{action}", {
    signal, body, params: { path: { id, action } },
  }).then(unwrap), refresh);
}
</script>
<template>
  <section class="inspection-panel">
    <nav class="inspection-line">
      <RouterLink
        v-if="id || orderId"
        :to="{ name: 'maint.failure.list', query: route.query }"
      >
        返回故障库
      </RouterLink>
      <RouterLink
        v-if="router.hasRoute('maint.failure.config')"
        :to="{ name: 'maint.failure.config' }"
      >
        子类常见现象与部位
      </RouterLink>
      <button
        v-if="id"
        :disabled="busy || save.busy.value"
        @click="save.reset(); refresh()"
      >
        重读案例
      </button>
    </nav>
    <p
      v-if="failure || list.failure.value || save.failure.value"
      role="alert"
    >
      {{ failure || list.failure.value || save.failure.value }}
    </p>
    <template v-if="!id">
      <h1>{{ orderId ? "来源工单的案例" : "故障库" }}</h1>
      <form
        v-if="!orderId"
        class="inspection-line"
        @submit.prevent="search()"
      >
        <label>现象、部位、原因、措施或工单号 <input
          v-model="keyword"
          type="search"
        ></label>
        <label>状态 <select v-model="status"><option value="">全部可见</option>
          <option
            v-for="(name, code) in labels"
            :key="code"
            :value="code"
          >{{ name }}</option>
        </select></label>
        <label><input
          v-model="typical"
          type="checkbox"
        >仅典型案例</label><button>查询</button>
      </form>
      <div
        v-if="list.data.value?.items?.length"
        class="scroll"
      >
        <table>
          <thead><tr><th>故障案例</th><th>来源工单</th><th>状态</th><th>更新时间</th></tr></thead>
          <tbody>
            <tr
              v-for="r in list.data.value.items"
              :key="r.id"
            >
              <td class="wrap">
                <RouterLink :to="{ name: 'maint.failure.detail', params: { id: r.id }, query: route.query }">
                  {{ r.typical ? "典型 · " : "" }}{{ r.title }}
                </RouterLink>
              </td>
              <td>{{ r.docNo }}</td><td>{{ labels[r.status ?? ""] }}</td><td>{{ formatDateTime(r.at) }}</td>
            </tr>
          </tbody>
        </table>
      </div>
      <p v-else-if="list.data.value">
        当前范围内暂无匹配案例。
      </p>
      <div
        v-if="list.data.value && !orderId"
        class="inspection-line"
      >
        <button
          :disabled="page === 1"
          @click="search(page - 1)"
        >
          上一页
        </button>
        <span>第 {{ page }} 页，共 {{ list.data.value.total }} 条</span>
        <button
          :disabled="page * pageSize >= (list.data.value.total ?? 0)"
          @click="search(page + 1)"
        >
          下一页
        </button>
      </div>
    </template>
    <template v-if="data?.row && !save.missing.value">
      <h1>{{ data.row.typical ? "典型 · " : "" }}{{ data.row.title }}</h1>
      <p>
        {{ labels[data.row.status ?? ""] }} · 第 {{ data.row.version }} 版 ·
        <RouterLink
          v-if="data.row.orderId && router.hasRoute('maint.work-order.detail')"
          :to="detailRoute(data.row.orderId)"
        >
          查原工单 {{ data.row.docNo }}
        </RouterLink><span v-else>{{ data.row.docNo }}</span>
      </p>
      <p>故障现象　{{ data.phenomenon }}</p>
      <p>部位与模式　{{ data.part }} · {{ data.mode }}</p>
      <p>完工记录所载原因　{{ data.cause ?? "未记录" }}</p>
      <p>处理措施　{{ data.measure ?? "未记录" }}</p>
      <p v-if="data.tags?.length">
        标签　{{ data.tags.join(" · ") }}
      </p>
      <div class="inspection-line">
        <button
          v-for="(file, index) in data.photos"
          :key="file"
          @click="photo = file"
        >
          完工照片 {{ index + 1 }}
        </button>
        <p
          v-if="image.failure.value"
          role="alert"
        >
          {{ image.failure.value }}
        </p>
        <img
          v-if="image.data.value?.base64 && /^image\/(jpeg|png|webp)$/.test(image.data.value.mimeType ?? '')"
          :src="'data:' + image.data.value.mimeType + ';base64,' + image.data.value.base64"
          alt="原工单完工照片"
        >
      </div>
      <p>备件更换以原装机记录为准。机旁耗用不计为装机。</p>
      <div class="inspection-line">
        <button
          v-for="op in data.availableActions"
          :key="op"
          :disabled="save.busy.value || save.conflict.value"
          @click="selected = op"
        >
          {{ op === "set-typical" ? data.row.typical ? "取消典型" : "标为典型" : actions[op] }}
        </button>
      </div>
      <form
        v-if="selected"
        @submit.prevent="act"
      >
        <fieldset
          class="inspection-stack"
          :disabled="save.busy.value || save.conflict.value"
        >
          <legend>{{ actions[selected] }}</legend>
          <template v-if="selected === 'approve'">
            <label>发布标题 <input
              v-model="title"
              required
              maxlength="200"
            ></label>
            <label>标签（用逗号分隔） <input v-model="tags"></label>
          </template>
          <label>办理意见 <textarea
            v-model.trim="comment"
            maxlength="500"
            :required="selected === 'reject'"
          /></label>
          <button class="inspection-primary">
            确认{{ actions[selected] }}
          </button>
        </fieldset>
      </form>
      <h2 v-if="data.history?.length">
        审编记录
      </h2>
      <p
        v-for="r in data.history"
        :key="r.version"
      >
        {{ formatDateTime(r.at) }} · {{ actions[r.action ?? ""] }} · {{ r.previousTitle }} → {{ r.title }} · {{ r.comment }}
      </p>
    </template>
  </section>
</template>
