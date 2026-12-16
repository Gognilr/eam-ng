import { computed, onBeforeUnmount, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { useQueryClient } from "@tanstack/vue-query";
import type { LedgerFilters, LedgerTreeKind } from "@/api/asset";
import { useAuthStore } from "@/app/stores/auth";
import { assetLists } from "./presentation";

const path = assetLists.equipment.path;
const uuid = /^[0-9a-f]{8}-(?:[0-9a-f]{4}-){3}[0-9a-f]{12}$/i;
export function isAssetId(value: unknown): value is string {
  return typeof value === "string" && uuid.test(value);
}

type SearchText = { url: string; q: string; draft: string };

export function useLedgerFilters() {
  const auth = useAuthStore();
  const route = useRoute();
  const router = useRouter();
  const cache = useQueryClient();
  const canLocate = computed(() => auth.can("asset:location:view"));
  const canClassify = computed(() => auth.can("asset:class:view"));

  // 只在此次登录的查询缓存中记住输入稿和已查文本；不能把业务检索词带到地址栏或下一账号。
  // 按导航记录区分“原列表 → 设备档案 → 该位置现装设备”中的两份列表。
  const form = ref({ q: "" });
  const submitted = ref("");
  const uiKey = ["equipment-ledger-text"] as const;
  // 账号/权限快照改变时由 Q-289 统一清空。看档案超过默认缓存期也不能丢失原检索词。
  cache.setQueryDefaults(uiKey, { gcTime: Infinity });
  const entryKey = () => [...uiKey, router.options.history.state.position] as const;
  let activeKey = entryKey();
  let activeUrl = "";
  function remember(url: string, q: string) {
    cache.setQueryData<SearchText>(activeKey, { url, q, draft: form.value.q });
  }
  function save() {
    if (activeUrl) remember(activeUrl, submitted.value);
    activeUrl = "";
  }
  watch(() => route.fullPath, (url) => {
    if (route.path !== path) {
      save();
      return;
    }
    activeKey = entryKey();
    activeUrl = url;
    const saved = cache.getQueryData<SearchText>(activeKey);
    submitted.value = saved?.url === url ? saved.q : "";
    form.value = { q: saved?.url === url ? saved.draft : "" };
  }, { immediate: true, flush: "sync" });
  onBeforeUnmount(save);
  watch(() => auth.user, () => {
    submitted.value = "";
    form.value = { q: "" };
  }, { deep: true, flush: "sync" });

  const issue = computed(() => {
    if (route.path !== path) return "";
    const { locationId, classId, history } = route.query;
    if ((locationId !== undefined && !isAssetId(locationId))
      || (classId !== undefined && !isAssetId(classId))
      || (history !== undefined && history !== "true" && history !== "false")) {
      return "筛选条件无效，请重置后重新选择。";
    }
    if (((locationId || history === "true") && !canLocate.value) || (classId && !canClassify.value)) {
      return "当前账号没有使用此筛选条件的权限，请重置后重新选择。";
    }
    return "";
  });
  const filters = computed<LedgerFilters>(() => {
    const { locationId, classId, history } = route.query;
    return {
      locationId: isAssetId(locationId) ? locationId.toLowerCase() : undefined,
      classId: isAssetId(classId) ? classId.toLowerCase() : undefined,
      history: history === "true",
      q: submitted.value || undefined,
    };
  });
  function apply(next: LedgerFilters, page = 1) {
    const query = {
      locationId: next.locationId, classId: next.classId, history: next.history ? "true" : undefined,
      page: page > 1 ? String(page) : undefined,
    };
    const url = router.resolve({ path, query }).fullPath;
    if (url === route.fullPath) submitted.value = next.q ?? "";
    else {
      // 与页码一起切换，避免提交新词时先请求旧页。
      remember(url, next.q ?? "");
      void router.replace({ path, query });
    }
  }
  function select(kind: LedgerTreeKind, id?: string) {
    apply({ ...filters.value, [kind === "location" ? "locationId" : "classId"]: id });
  }
  function reset() {
    form.value = { q: "" };
    apply({});
  }
  return { form, canLocate, canClassify, issue, filters, apply, select, reset };
}
