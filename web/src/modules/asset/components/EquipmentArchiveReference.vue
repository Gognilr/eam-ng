<script setup lang="ts">
import { computed } from "vue";
import { useQuery } from "@tanstack/vue-query";
import { getArchiveReference, type ArchiveReference } from "@/api/asset";
import type { components } from "@/api/generated/schema";
import { ApiError, httpStatus } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";
import { assetUuid } from "../history-display";

const props = defineProps<{ field: ArchiveReference; equipment: components["schemas"]["EquipmentArchiveRef"] }>();
const labels = { classId: "设备分类", modelId: "设备型号", manufacturerId: "制造商" };
const auth = useAuthStore();
const session = auth.user;
const actor = assetUuid(session?.id);
const label = labels[props.field];
// Q-440、461、465：目录权限独立于实物查看权，型号需同时具备两项。
const allowed = computed(() => !!actor && session === auth.user && actor === auth.user?.id
  && auth.can("asset:equipment:view")
  && (props.field === "manufacturerId" || auth.can("asset:class:view"))
  && (props.field === "classId" || auth.can("asset:model:edit")));
const target = computed(() => {
  const { field, equipment } = props;
  const id = assetUuid(equipment[field]);
  if (!allowed.value || !id || !assetUuid(equipment.id) || equipment.version == null
    || !Number.isSafeInteger(equipment.version) || equipment.version < 0
    || (field === "classId" && (!equipment.domainCode || !equipment.specialtyCode))
    || (field === "modelId" && !assetUuid(equipment.classId))) return;
  return { actor, equipmentId: equipment.id, version: equipment.version, field, id };
});
const reference = useQuery({
  queryKey: computed(() => ["asset", "archive-reference", target.value] as const),
  enabled: computed(() => !!target.value),
  queryFn: async ({ queryKey: [, , key], signal }) => {
    if (!key || !allowed.value) throw new Error("请重新核对档案。");
    const row = await getArchiveReference(key.field, key.id, props.equipment, signal);
    const name = typeof row?.name === "string" ? row.name.trim() : "";
    if (!name || assetUuid(name) || typeof row?.enabled !== "boolean") return null;
    return row.enabled ? name : name + "（已停用）";
  },
  gcTime: 0,
  staleTime: 0,
});
const display = computed(() => {
  if (!allowed.value) return "无查看权限";
  if (props.equipment[props.field] == null) return "未登记";
  if (!target.value) return "无法核对";
  if (reference.isPaused.value) return "网络已断开";
  if (reference.isFetching.value || reference.isPending.value) return "正在读取…";
  const error = reference.error.value;
  if (error instanceof ApiError && error.status === httpStatus.forbidden) return "无查看权限";
  if (error instanceof ApiError && error.status === httpStatus.notFound) return "无可见记录";
  if (error) return { failure: "读取失败" };
  return reference.data.value ?? { failure: "无法核对" };
});
</script>

<template>
  <div>
    <dt>{{ label }}</dt>
    <dd aria-live="polite">
      {{ typeof display === "string" ? display : display.failure }}
      <button
        v-if="typeof display !== 'string'"
        type="button"
        :aria-label="'重新读取' + label"
        @click="reference.refetch()"
      >
        重试
      </button>
    </dd>
  </div>
</template>

<style scoped>
dt { color: var(--c-text-2); font-size: 12px; }
dd { margin: 3px 0 0; }
button { color: var(--c-ink); text-decoration: underline; border: 0; background: transparent; cursor: pointer; }
</style>
