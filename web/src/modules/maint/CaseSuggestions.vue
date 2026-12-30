<script setup lang="ts">
import { useRouter } from "vue-router";
import { client, unwrap } from "@/api/client";
import { useAuthStore } from "@/app/stores/auth";
import { useInspectionRead } from "../inspection/requests";

const props = defineProps<{ orderId?: string; equipmentId?: string; phenomena?: string }>();
const auth = useAuthStore();
const router = useRouter();
const { data, failure } = useInspectionRead(() => auth.can("maint:case:view") &&
  (props.orderId || (props.equipmentId && props.phenomena))
  ? { orderId: props.orderId, equipmentId: props.equipmentId, phenomena: props.phenomena } : undefined,
(query, signal) => client.GET("/api/v1/maint/fault-cases/recommend", { signal, params: { query } }).then(unwrap), false);
</script>
<template>
  <p
    v-if="failure"
    role="alert"
  >
    相似案例暂不可用。{{ failure }}
  </p>
  <details v-if="data?.length">
    <summary>同子类、同现象的已发布案例（{{ data.length }}）</summary>
    <article
      v-for="c in data"
      :key="c.orderId"
    >
      <strong>{{ c.typical ? "典型 · " : "" }}{{ c.title }}</strong>
      <p>原记录原因　{{ c.cause ?? "未载明" }}　处理措施　{{ c.measure }}</p>
      <RouterLink
        v-if="router.hasRoute('maint.failure.source') && c.orderId"
        :to="{ name: 'maint.failure.source', params: { orderId: c.orderId } }"
        target="_blank"
        rel="noopener"
      >
        查看 {{ c.docNo }} 的案例
      </RouterLink>
    </article>
  </details>
</template>
