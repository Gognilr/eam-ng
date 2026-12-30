<script setup lang="ts">
import { ref } from "vue";
import { useRouter } from "vue-router";
import CaseSuggestions from "./CaseSuggestions.vue";
import { client, unwrap } from "@/api/client";
import { formatDateTime } from "@/utils/date-time";
import { localInstant } from "../inspection/anomaly";
import { useInspectionRead, useInspectionWrite } from "../inspection/requests";
import AnomalyPhotos from "../inspection/components/AnomalyPhotos.vue";
import { detailRoute, type Schema } from "./desk";

const router = useRouter();
const code = ref("");
const location = ref(false);
const at = ref("");
const selected = ref<{ code: string; location: boolean; occurredAt?: string }>();
const { data: target, failure, busy } = useInspectionRead(() => selected.value, (query, signal) =>
  client.GET("/api/v1/maint/desk/target", { params: { query }, signal }).then(unwrap));
const symptom = ref("");
const phenomenon = ref("");
const priority = ref("");
const uploading = ref(false);
const photos = ref<Schema["ReportPhoto"][]>([]);
const write = useInspectionWrite();
const saved = ref(false);
function lookup() {
  if (!code.value.trim()) return;
  selected.value = { code: code.value.trim(), location: location.value, occurredAt: localInstant(at.value) };
  photos.value = [];
  phenomenon.value = priority.value = symptom.value = "";
  write.reset();
}
function save() {
  const t = target.value;
  if (!t?.equipmentId || !t.locationId || !t.installationId || !t.occurredAt || uploading.value || saved.value) return;
  const text = symptom.value.trim() || t.phenomena?.find(v => v.code === phenomenon.value)?.name;
  if (!text) return;
  const body: Schema["DraftWrite"] = {
    report: { equipmentId: t.equipmentId, locationId: t.locationId, installationId: t.installationId,
      occurredAt: t.occurredAt, symptom: text },
    photos: photos.value, priority: priority.value || undefined, phenomenon: phenomenon.value || undefined,
  };
  void write.submit(body, (key, signal) => client.POST("/api/v1/maint/desk", {
    body, signal, params: { header: { "Idempotency-Key": key } },
  }).then(unwrap), (receipt) => {
    saved.value = true;
    if (receipt.id) void router.replace(detailRoute(receipt.id));
  });
}
</script>
<template>
  <section class="inspection-panel">
    <RouterLink :to="{ name: 'maint.work-order.list' }">
      返回工单台账
    </RouterLink>
    <h1>新建报修</h1>
    <form
      v-if="!target"
      class="inspection-line"
      @submit.prevent="lookup"
    >
      <label><select v-model="location"><option :value="false">设备编码</option><option :value="true">位号</option></select>
        <input
          v-model.trim="code"
          required
        ></label>
      <label>发生时间（厂区时间，留空取核对时刻）<input
        v-model="at"
        type="datetime-local"
      ></label>
      <button :disabled="busy">
        核对设备
      </button>
    </form>
    <p
      v-if="failure"
      role="alert"
    >
      {{ failure }}
    </p>
    <form
      v-if="target"
      @submit.prevent="save"
    >
      <fieldset
        class="inspection-stack"
        :disabled="write.busy.value || saved"
      >
        <legend>报修原件</legend>
        <strong>{{ target.code }} · {{ target.name }} · 位号 {{ target.tag }}</strong>
        <span>发生于 {{ formatDateTime(target.occurredAt) }}</span>
        <label v-if="target.phenomena?.length">故障现象 <select v-model="phenomenon">
          <option value="">填写描述</option><option
            v-for="p in target.phenomena"
            :key="p.code"
            :value="p.code"
          >{{ p.name }}</option>
        </select></label>
        <CaseSuggestions
          :equipment-id="target.equipmentId"
          :phenomena="phenomenon"
        />
        <label>现场描述 <textarea
          v-model="symptom"
          :required="!phenomenon"
          maxlength="500"
          rows="3"
        /></label>
        <label>优先级 <select v-model="priority"><option value="">按工单配置</option>
          <option
            v-for="p in target.priorities"
            :key="p.code"
            :value="p.code"
          >{{ p.name }}</option>
        </select></label>
        <AnomalyPhotos
          v-model="photos"
          v-model:uploading="uploading"
        />
        <p
          v-if="write.failure.value"
          role="alert"
        >
          {{ write.failure.value }}
        </p>
        <div class="inspection-line">
          <button
            type="button"
            :disabled="uploading"
            @click="selected = undefined"
          >
            重新核对对象
          </button>
          <button
            class="inspection-primary"
            :disabled="uploading || write.conflict.value"
          >
            保存草稿并核对
          </button>
        </div>
      </fieldset>
    </form>
  </section>
</template>
