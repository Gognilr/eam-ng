import { computed, reactive, ref, watch, type Ref } from "vue";
import { useAuthStore } from "@/app/stores/auth";
import type { components } from "@/api/generated/schema";
import { isAssetId } from "./use-ledger-filters";

export type LabelKind = "equipment" | "location";
export type LabelTarget = { kind: LabelKind; id: string; code: string; name: string; tag?: string };
type Source = components["schemas"]["EquipmentLedgerRef"] & components["schemas"]["LocationRef"];

// B01 §3.6、Q-671。只读原对象字段，不从显示文字、历史行键或位号推断编码。
export function labelTarget(kind: LabelKind, row: Source): LabelTarget | undefined {
  if (!isAssetId(row.id) || typeof row.name !== "string" || !row.name.trim()
    || row.installationId || row.removedAt || row.installedAt) return;
  const id = row.id.toLowerCase();
  const name = row.name;
  if (kind === "equipment") {
    if (row.code != null || row.nodeType != null || typeof row.equipCode !== "string"
      || !/^EQ[0-9]{7}$/.test(row.equipCode)) return;
    return { kind, id, name, code: row.equipCode, tag: isAssetId(row.locationId) ? row.tagNo : undefined };
  }
  if (row.equipCode != null || !row.nodeType || typeof row.code !== "string"
    || !/^[A-Za-z0-9._-]{1,20}$/.test(row.code)
    || (["TAG", "SUB_TAG"].includes(row.nodeType) && !row.tagNo?.trim())) return;
  return { kind, id, name, code: row.code, tag: row.tagNo };
}

export function validBatch(kind: LabelKind, items: LabelTarget[]) {
  return items.length > 0 && items.every((item) => item.kind === kind && isAssetId(item.id))
    && new Set(items.map((item) => item.id)).size === items.length
    && new Set(items.map((item) => item.code)).size === items.length;
}

export function useLabelAccess(kind: LabelKind) {
  const auth = useAuthStore();
  return computed(() => isAssetId(auth.user?.id) && auth.can("asset:label:print")
    && auth.can(kind === "equipment" ? "asset:equipment:view" : "asset:location:view"));
}

export function useLabelBatch(kind: LabelKind, scope: Ref<string | undefined>) {
  const auth = useAuthStore();
  const allowed = useLabelAccess(kind);
  const enabled = computed(() => allowed.value && !!scope.value);
  const items = ref<LabelTarget[]>([]);
  function replace(value: LabelTarget[]) { items.value = value; }
  watch([() => auth.user, scope], () => replace([]), { deep: true, flush: "sync" });
  return reactive({ enabled, items, replace });
}

export type LabelBatch = ReturnType<typeof useLabelBatch>;
