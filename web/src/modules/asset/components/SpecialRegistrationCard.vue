<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from "vue";
import { getSpecialEquipmentRegistration } from "@/api/equipment-special-registration";
import { ApiError, errorMessage } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";

const props = defineProps<{ equipmentId: string }>();
const auth = useAuthStore();
const allowed = computed(() => auth.can("asset:equipment:edit"));
const requested = ref(false);
const loading = ref(false);
const failure = ref("");
const fields = shallowRef<{ label: string; value: string }[]>([]);
let request = 0;

function reset(): void {
  request++;
  requested.value = false;
  loading.value = false;
  failure.value = "";
  fields.value = [];
}
watch([() => props.equipmentId, () => auth.user], reset, { deep: true, flush: "sync" });
onBeforeUnmount(reset);

async function read(): Promise<void> {
  const id = props.equipmentId;
  if (!id || !allowed.value || loading.value) return;
  const current = ++request;
  requested.value = true;
  loading.value = true;
  failure.value = "";
  fields.value = [];
  try {
    const data = await getSpecialEquipmentRegistration(id);
    if (current !== request) return;
    if (!data.id || data.equipmentId !== id) throw new Error("登记数据与当前设备不符。");
    // 只展示服务器保存的固定登记信息，不解释动态参数与附件、不计算检验结论。
    const recorded: [string, string | number | undefined][] = [
      ["使用登记证号", data.regCertNo], ["登记代码", data.registerCode], ["设备代码", data.deviceCode],
      ["单位内部编号", data.internalNo], ["检验机构", data.inspectionOrg], ["上次检验日期", data.lastInspectionDate],
      ["检验结论（原记录）", data.inspectionConclusion], ["检验周期（月）", data.inspectionCycleMonths],
      ["下次检验日期", data.nextInspectionDate], ["安全等级", data.safetyGrade],
    ];
    fields.value = recorded.map(([label, value]) => ({ label, value: value == null || value === "" ? "未登记" : String(value) }));
    if (data.nextDateManual && data.nextInspectionDate) fields.value.push({ label: "下次日期来源", value: "人工登记" });
  } catch (error) {
    if (current === request) {
      failure.value = error instanceof ApiError && [401, 403, 404].includes(error.status)
        ? "当前没有可读取的登记记录。" : errorMessage(error);
    }
  } finally {
    if (current === request) loading.value = false;
  }
}
</script>

<template>
  <section
    v-if="allowed"
    class="panel registration"
    aria-label="特种设备登记"
  >
    <header class="tool-heading">
      <div>
        <h2>特种设备登记</h2>
        <p class="page-note">
          仅显示当前实物登记，不是历史安装时的登记快照。
        </p>
      </div>
      <el-button
        :disabled="loading"
        :loading="loading"
        @click="read"
      >
        {{ requested ? "重新读取登记" : "读取特种设备登记" }}
      </el-button>
    </header>
    <p
      v-if="loading"
      role="status"
    >
      正在读取登记…
    </p>
    <p
      v-if="failure"
      class="tool-error"
      role="alert"
    >
      {{ failure }}
    </p>
    <dl
      v-if="fields.length"
      class="tool-summary"
    >
      <div
        v-for="field in fields"
        :key="field.label"
      >
        <dt>{{ field.label }}</dt><dd>{{ field.value }}</dd>
      </div>
    </dl>
  </section>
</template>

<style scoped>
.registration { padding: 16px 18px; min-width: 0; overflow-wrap: anywhere; }
h2 { margin: 0; font-size: 16px; }
.tool-summary > div { min-width: 0; }
</style>
