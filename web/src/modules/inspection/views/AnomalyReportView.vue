<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { useAuthStore } from "@/app/stores/auth";
import { inspection, type InspectionSchema as Schema } from "@/api/inspection";
import { useInspectionRead, useInspectionWrite, validVersion } from "../requests";
import AnomalyPhotos from "../components/AnomalyPhotos.vue";
import { localInstant } from "../anomaly";

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();
const canReturn = computed(() => auth.can("inspection:anomaly:view") && router.hasRoute("inspection.anomaly.list"));
const code = ref("");
const location = ref(false);
const selection = ref<{ code: string; location: boolean }>();
const target = useInspectionRead(() => selection.value, inspection.anomalyTarget);
const write = useInspectionWrite();
const itemId = ref("");
const point = ref("");
const level = ref<Schema["AnomalyReport"]["level"]>("WARN");
const phenomenon = ref("");
const description = ref("");
const at = ref("");
const photos = ref<Schema["AnomalyPhoto"][]>([]);
const uploading = ref(false);
const receipt = ref<Schema["AnomalyReceipt"]>();
const item = computed(() => target.data.value?.items?.find((entry) => entry.id === itemId.value));
watch([code, location], () => {
  selection.value = undefined;
  level.value = location.value ? "URGENT" : "WARN";
  itemId.value = point.value = phenomenon.value = description.value = at.value = "";
  photos.value = [];
});
watch(itemId, () => { point.value = ""; phenomenon.value = ""; });
watch(phenomenon, () => {
  const choice = target.data.value?.phenomena?.find((x) => x.code === phenomenon.value);
  if (choice?.defaultLevel && !location.value && level.value !== "URGENT") level.value = choice.defaultLevel;
});

function report() {
  const selected = target.data.value;
  if (!selected || receipt.value || uploading.value || !description.value.trim() ||
      (itemId.value && !validVersion(item.value?.version))) return;
  const body: Schema["AnomalyReport"] = {
    equipmentId: selected.equipmentId ?? undefined, locationId: selected.locationId ?? undefined,
    checkItemId: item.value?.id, itemVersion: item.value?.version, pointCode: point.value || undefined,
    level: level.value, phenomenonCode: phenomenon.value || undefined, foundAt: localInstant(at.value),
    description: description.value.trim(), photos: photos.value,
  };
  void write.submit(body, (key, signal) => inspection.reportAnomaly(body, key, signal),
    (result) => { receipt.value = result; });
}
</script>

<template>
  <section class="inspection-panel">
    <RouterLink
      v-if="canReturn"
      :to="{ name: 'inspection.anomaly.list', query: route.query }"
    >
      返回异常台账
    </RouterLink>
    <h1>上报巡检异常</h1>
    <p
      v-if="level === 'URGENT'"
      role="alert"
    >
      请同时电话通知值班人员。登记异常不能确认抢修、隐患或通知送达。
    </p>
    <template v-if="receipt">
      <p role="status">
        异常已登记{{ receipt.replayed ? "，已核对原回执" : "" }}。后续进度以实际关联为准。
      </p>
      <RouterLink
        v-if="receipt.id && canReturn && router.hasRoute('inspection.anomaly.detail')"
        :to="{ name: 'inspection.anomaly.detail', params: { id: receipt.id }, query: route.query }"
      >
        查看处置进度
      </RouterLink>
      <button
        type="button"
        @click="receipt = undefined; code = ''; write.reset()"
      >
        继续上报另一项
      </button>
    </template>
    <fieldset
      v-else
      class="inspection-stack"
      :disabled="write.busy.value"
    >
      <legend>现场对象</legend>
      <form
        class="inspection-line"
        @submit.prevent="selection = { code: code.trim(), location }"
      >
        <label><input
          v-model="location"
          type="checkbox"
          :disabled="uploading"
        > 紧急情况仅报位置</label>
        <label>{{ location ? "位置位号" : "设备编码" }}
          <input
            v-model="code"
            required
            :disabled="uploading"
          ></label>
        <button
          type="submit"
          :disabled="!code.trim() || uploading"
        >
          核对对象
        </button>
      </form>
      <p
        v-if="target.failure.value"
        role="alert"
      >
        {{ target.failure.value }}
      </p>
      <p
        v-if="target.busy.value"
        role="status"
      >
        正在核对当前实物和范围…
      </p>
      <form
        v-if="target.data.value"
        class="inspection-stack"
        @submit.prevent="report"
      >
        <strong>{{ target.data.value.code }} · {{ target.data.value.name }}</strong>
        <div class="inspection-grid">
          <label v-if="target.data.value.items?.length">检查项
            <select v-model="itemId"><option value="">非检查项上报</option>
              <option
                v-for="row in target.data.value.items"
                :key="row.id"
                :value="row.id"
              >{{ row.name }}</option>
            </select>
          </label>
          <label v-if="item?.points?.length">测点
            <select
              v-model="point"
              required
            ><option value="">请选择测点</option>
              <option
                v-for="p in item.points"
                :key="p.code"
                :value="p.code"
              >{{ p.name }} · {{ p.code }}</option>
            </select>
          </label>
          <label>现象 <select v-model="phenomenon"><option value="">其他，填写现场说明</option>
            <option
              v-for="p in target.data.value.phenomena"
              :key="p.code"
              :value="p.code"
            >{{ p.name }}</option>
          </select></label>
          <label>级别 <select
            v-model="level"
            :disabled="location"
          >
            <option value="WARN">预警</option><option value="ALARM">报警</option><option value="URGENT">紧急</option>
          </select></label>
          <label>发现时间（厂区时间，留空取本次上报时间）<input
            v-model="at"
            type="datetime-local"
          ></label>
        </div>
        <label>现场说明 <textarea
          v-model="description"
          required
          rows="3"
        /></label>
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
        <button
          v-if="write.conflict.value"
          type="button"
          @click="write.reset(); itemId = ''; target.refresh()"
        >
          重新核对实物及版本
        </button>
        <button
          type="submit"
          class="inspection-primary"
          :disabled="uploading || !description.trim() || write.conflict.value"
        >
          {{ level === "URGENT" ? "登记紧急异常" : "提交异常" }}
        </button>
      </form>
    </fieldset>
  </section>
</template>
