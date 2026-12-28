<script setup lang="ts">
import { ref, watch } from "vue";
import { client, unwrap } from "@/api/client";

const props = defineProps<{ id: string; instance: string }>();
type Field = { label: string; before: string; after: string };
const lines = ref<{ title: string; fields: Field[] }[]>([]);
const loading = ref(true);
const labels: Record<string, string> = {
  name: "名称", remark: "备注", class_id: "设备分类", manufacturer_id: "制造商", model_id: "型号",
  serial_no: "出厂编号", manufacture_date: "制造日期", commission_date: "投用日期",
  special_equipment: "特种设备", se_kind_code: "特种设备种类", se_catalog_code: "特种设备目录",
  asset_category_code: "资产类别", fin_asset_no: "财务资产编号", design_tag_no: "设计位号",
  parameters: "参数与模板", attrs: "设备参数", attr_version_id: "参数模板版本", owner_org_id: "属地",
  dynamic_seal_count: "动密封点", static_seal_count: "静密封点", use_status: "使用状态",
  tech_status: "技术状态", custodian_org_id: "保管单位", location_id: "安装位置",
  unit_code: "装置编码", area_code: "单元编码", position_code: "拟建位置编码", pipeline_tag: "管线号",
  specialty_code: "专业", domain_code: "设备域",
};
function value(v: unknown): string {
  if (v == null) return "未登记";
  if (typeof v === "boolean") return v ? "是" : "否";
  return typeof v === "object" ? JSON.stringify(v, null, 2) : String(v);
}
function record(v: unknown): v is Record<string, unknown> {
  return !!v && typeof v === "object" && !Array.isArray(v);
}
watch(() => [props.id, props.instance], async ([id, instance], _, cleanup) => {
  const abort = new AbortController();
  cleanup(() => abort.abort());
  lines.value = [];
  loading.value = true;
  try {
    const rows = await unwrap(await client.GET("/api/v1/asset/equipment-reviews", {
      cache: "no-store", signal: abort.signal,
    }));
    if (abort.signal.aborted) return;
    const row = rows.find((r) => r.id === id && r.instanceId === instance);
    lines.value = (row?.changes ?? []).map((change: unknown, index) => {
      if (!record(change) || !record(change.changes)) throw new Error();
      const fields = Object.entries(change.changes).map(([key, diff]) => {
        if (!record(diff)) throw new Error();
        return { label: labels[key.replace(/[A-Z]/g, (c) => "_" + c.toLowerCase())] ?? key,
          before: value(diff.before), after: value(diff.after) };
      });
      const title = change.equipment ? "设备 " + change.equipment + " · 原版本 " + change.version : "新增设备 " + (index + 1);
      return { title, fields: typeof change.reason === "string" ? [{ label:"申请原因", before:"—", after:change.reason },...fields] : fields };
    });
  } catch {
    if (!abort.signal.aborted) lines.value = [];
  } finally {
    if (!abort.signal.aborted) loading.value = false;
  }
}, { immediate: true });
</script>
<template>
  <section aria-label="设备主档核对">
    <p
      v-if="loading"
      role="status"
    >
      正在核对原申请…
    </p>
    <p
      v-else-if="!lines.length"
      role="alert"
    >
      无法核对本次申请，请先刷新待办并检查当前权限。
    </p>
    <template v-else>
      <p>共 {{ lines.length }} 项。确认后由原申请人按原内容办理，当前台账尚未改变。</p>
      <details
        v-for="(line, index) in lines"
        :key="index"
        :open="lines.length === 1"
      >
        <summary>{{ line.title }}</summary>
        <table>
          <thead><tr><th>字段</th><th>原值</th><th>申请值</th></tr></thead>
          <tbody>
            <tr
              v-for="field in line.fields"
              :key="field.label"
            >
              <th scope="row">
                {{ field.label }}
              </th><td>{{ field.before }}</td><td>{{ field.after }}</td>
            </tr>
          </tbody>
        </table>
      </details>
    </template>
  </section>
</template>
<style scoped>
table { width: 100%; table-layout: fixed; border-collapse: collapse; }
th, td { text-align: left; padding: 6px; border-bottom: 1px solid var(--c-line); white-space: pre-wrap; overflow-wrap: anywhere; }
summary { cursor: pointer; padding-block: 8px; }
</style>
