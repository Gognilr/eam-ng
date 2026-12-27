import { computed, ref, shallowRef, watch, type Ref } from "vue";
import { useQuery } from "@tanstack/vue-query";
import { assetPageSize, listAssets, searchLedger, type AssetListKind } from "@/api/asset";
import { ApiError, httpStatus } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";
import { isAssetId, type useLedgerFilters } from "./use-ledger-filters";
import { checkedPage, numeric, parameterRequest, type Selection } from "./ledger-parameters";

export function useLedgerQuery(
  kind: Ref<AssetListKind>, page: Ref<number>, readable: Ref<boolean>, ledger: ReturnType<typeof useLedgerFilters>,
) {
  const auth = useAuthStore();
  const { filters, parameters, revision, apply } = ledger;
  const session = ref(0);
  const verified = shallowRef<{ id: string; level: number } | null>();
  watch(() => auth.user, () => {
    session.value++;
    verified.value = undefined;
  }, { deep: true, flush: "sync" });
  watch(() => filters.value.classId, () => { verified.value = undefined; }, { flush: "sync" });
  watch(verified, (node) => {
    // hardcode-ok: 主数据标准第 5 节，仅第三级保留参数。
    if (node !== undefined && node?.level !== 3) parameters.value = {};
  });
  // 仅当前实物使用分类树复核过的子类。上级分类与安装履历保留原查询。
  const mode = computed(() => {
    const { classId, history } = filters.value;
    if (!readable.value) return "off";
    if (kind.value !== "equipment" || !classId || history) return "basic";
    const node = verified.value;
    if (!node || node.id !== classId) return "waiting";
    // hardcode-ok: 主数据标准第 5 节的第三级子类。
    if (node.level !== 3) return "basic";
    return isAssetId(auth.user?.id) ? "parameters" : "off";
  });
  const enabled = computed(() => mode.value === "parameters" || mode.value === "basic");
  const list = useQuery({
    // 条件值留在本次导航的内存中，键里仅用提交序号区分参数变更。
    queryKey: computed(() => ["asset", "list", kind.value, page.value,
      kind.value === "equipment" ? filters.value : undefined, mode.value, revision.value] as const),
    enabled, staleTime: 0, gcTime: 0, retry: false,
    queryFn: async ({ queryKey: [, , resource, current, criteria, source, serial], signal }) => {
      if (!enabled.value || source !== mode.value || serial !== revision.value) throw new Error("请重新核对查询范围。");
      if (source === "parameters" && criteria?.classId) {
        const { selection } = parameters.value;
        const body = { classId: criteria.classId, locationId: criteria.locationId, q: criteria.q,
          page: current, size: assetPageSize, ...parameterRequest(selection) };
        const numbers = new Set(selection?.fields.filter(numeric).map((f) => "equipment.attr." + f.fieldPath));
        const result = await searchLedger(body, numbers, signal);
        return checkedPage(result, body, selection);
      }
      const result = await listAssets(resource, current, criteria, signal);
      if (result.kind === "equipment" && criteria?.history && result.items?.some((row) =>
        !isAssetId(row.id) || !isAssetId(row.installationId) || !isAssetId(row.locationId) || !row.installedAt)) {
        throw new Error("未能核对实物与安装记录，请重新读取。");
      }
      return { ...result, settings: undefined, columns: [] };
    },
  });
  const result = computed(() => enabled.value && list.isSuccess.value && !list.isPaused.value && !list.isFetching.value
    && list.data.value?.kind === kind.value && list.data.value.page === page.value ? list.data.value : undefined);
  const detail = computed(() => mode.value === "parameters" ? result.value : undefined);
  watch(detail, (value) => {
    if (value) parameters.value = { selection: value.settings, confirm: parameters.value.confirm };
  });
  watch(list.error, (error) => {
    if (!error || mode.value !== "parameters") return;
    const conflict = error instanceof ApiError && error.status === httpStatus.conflict && parameters.value.selection;
    // 丢弃旧条件、列和排序。仅一次空条件重取目录，未确认不开放结果、翻页或制签。
    parameters.value = { confirm: !!parameters.value.selection || parameters.value.confirm };
    if (conflict) revision.value++;
  });
  const confirming = computed(() => !!detail.value && !!parameters.value.confirm);
  const data = computed(() => confirming.value ? undefined : result.value);
  const error = computed(() => {
    const failure = list.error.value;
    if (mode.value !== "parameters" || !(failure instanceof ApiError)
      || failure.status === httpStatus.forbidden || failure.status === httpStatus.notFound) return failure;
    return new Error("参数查询失败，请重新读取并核对条件。");
  });
  function submitParameters(selection?: Selection) {
    if (detail.value && selection?.versionId === detail.value.settings?.versionId)
      apply(filters.value, 1, { selection });
  }
  return { verified, session, enabled, list, data, detail, confirming, error, submitParameters };
}
