<script setup lang="ts">
import { computed } from "vue";
import { useQuery } from "@tanstack/vue-query";
import { getEquipmentParameters } from "@/api/asset";
import type { components } from "@/api/generated/schema";
import { ApiError, httpStatus } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";
import { assetUuid } from "../history-display";

type Archive = Pick<components["schemas"]["EquipmentArchiveRef"], "id" | "version" | "attrVersionId">;
type Row = components["schemas"]["EquipmentParameterRow"];
const props = defineProps<{ archive: Archive & { revision: number } }>();
defineEmits<{ refresh: [] }>();
const auth = useAuthStore();
const session = auth.user;
const actor = assetUuid(session?.id);
const allowed = computed(() => !!actor && session === auth.user && actor === auth.user?.id && auth.can("asset:equipment:view"));
const target = computed(() => {
  const { id, version, attrVersionId, revision } = props.archive;
  if (!allowed.value || !id || !assetUuid(id) || !assetUuid(attrVersionId)
    || version == null || !Number.isSafeInteger(version) || version < 0) return;
  return { actor, revision, id, version, attrVersionId };
});

// Q-682 只接受本次授权的展示文本，不从主档补值，也不解释引用。
function displayText(value: unknown): value is string {
  return typeof value === "string" && !/[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}/i.test(value);
}
function validRow(row: Row) {
  return row && displayText(row.name) && row.name.trim()
    && (row.groupName == null || displayText(row.groupName))
    && (row.unit == null || displayText(row.unit))
    && Array.isArray(row.values) && row.values.every(displayText);
}
const query = useQuery({
  queryKey: computed(() => ["asset", "equipment-parameters", target.value] as const),
  enabled: computed(() => !!target.value),
  queryFn: async ({ queryKey: [, , key], signal }) => {
    if (!key || !allowed.value) throw new Error("请重新核对档案。");
    const data = await getEquipmentParameters(key.id, signal);
    if (!data || data.equipmentId !== key.id || data.version !== key.version || !Array.isArray(data.parameters)) return null;
    if (data.attrVersionId == null && !data.parameters.length) return "missing";
    if (data.attrVersionId !== key.attrVersionId || !data.parameters.every(validRow)) return null;
    // 只合并连续同组的字段，保留原版的侧名、侧序及无组名字段的位置。
    const groups: { name?: string | null; rows: Row[] }[] = [];
    for (const row of data.parameters) {
      const last = groups.at(-1);
      if (last && last.name === row.groupName) last.rows.push(row);
      else groups.push({ name: row.groupName, rows: [row] });
    }
    return groups;
  },
  retry: false,
  gcTime: 0,
  staleTime: 0,
});

const missing = "缺少原版参数资料，暂时无法显示。请联系设备员核对。";
const mismatch = { message: "无法核对这台设备的技术参数，请重新读取档案。", refresh: true };
const display = computed(() => {
  if (!allowed.value) return "无查看权限。";
  if (props.archive.attrVersionId == null) return missing;
  if (!target.value) return mismatch;
  if (query.isPaused.value) return "网络已断开，恢复连接后再读取。";
  if (query.isFetching.value || query.isPending.value) return "正在读取…";
  const error = query.error.value;
  if (error instanceof ApiError && error.status === httpStatus.forbidden) return "无查看权限。";
  if (error instanceof ApiError && error.status === httpStatus.notFound) return "无可见记录，请返回台账重新选择。";
  if (error) return { message: "技术参数读取失败。", refresh: false };
  const data = query.data.value;
  if (data === "missing") return missing;
  if (!data || !query.isSuccess.value) return mismatch;
  return data.length ? data : "暂无可显示的技术参数。";
});
</script>

<template>
  <section
    class="panel parameters"
    aria-label="技术参数"
  >
    <h2>技术参数</h2>
    <p
      v-if="typeof display === 'string'"
      role="status"
    >
      {{ display }}
    </p>
    <p
      v-else-if="!Array.isArray(display)"
      role="alert"
    >
      {{ display.message }}
      <button
        type="button"
        @click="display.refresh ? $emit('refresh') : query.refetch()"
      >
        {{ display.refresh ? '重新读取档案' : '重试' }}
      </button>
    </p>
    <template v-else>
      <div
        v-for="(group, index) in display"
        :key="index"
        class="group"
      >
        <h3 v-if="group.name">
          {{ group.name }}
        </h3>
        <dl>
          <div
            v-for="(row, position) in group.rows"
            :key="position"
          >
            <dt>{{ row.name }}</dt>
            <dd>
              <span
                v-for="(value, item) in row.values"
                :key="item"
              >{{ value }}</span>
              <span v-if="!row.values.length">—</span>
              <span v-if="row.unit">{{ row.unit }}</span>
            </dd>
          </div>
        </dl>
      </div>
    </template>
  </section>
</template>

<style scoped>
.parameters { padding: 16px 18px; overflow-wrap: anywhere; }
h2 { margin: 0; font-size: 16px; }
p { margin: 8px 0 0; color: var(--c-text-2); }
button { color: var(--c-ink); text-decoration: underline; border: 0; background: transparent; cursor: pointer; }
.group { margin-top: 12px; padding-top: 12px; border-top: 1px solid var(--c-line); }
h3 { margin: 0 0 8px; font-size: 14px; }
dl { display: grid; grid-template-columns: repeat(auto-fit, minmax(min(100%, 220px), 1fr)); gap: 10px 18px; margin: 0; }
dt { color: var(--c-text-2); font-size: 13px; }
dd { display: flex; flex-wrap: wrap; gap: 2px 6px; margin: 3px 0 0; font-variant-numeric: tabular-nums; }
dd span { min-width: 0; white-space: pre-wrap; }
</style>
