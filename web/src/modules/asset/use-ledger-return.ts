import { onBeforeUnmount, onMounted, watch, type Ref } from "vue";
import { useQueryClient } from "@tanstack/vue-query";
import { useRoute, useRouter } from "vue-router";
import { useAuthStore } from "@/app/stores/auth";
import { assetLists } from "./presentation";

type ReturnAnchor = { listUrl: string; target: string };

/** 仅记原路返回的链接，不缓存已读行或把业务状态写进浏览器历史。 */
export function useLedgerReturn(root: Ref<HTMLElement | undefined>, ready: Ref<boolean>) {
  const route = useRoute();
  const router = useRouter();
  const auth = useAuthStore();
  const cache = useQueryClient();
  const path = assetLists.equipment.path;
  const key = () => ["equipment-ledger-return-anchor", router.options.history.state.position] as const;
  const saved = route.path === path ? cache.getQueryData<ReturnAnchor>(key()) : undefined;
  let pending = saved?.listUrl === route.fullPath && saved.target === router.options.history.state.forward
    ? saved.target : undefined;
  // 恢复请求只消费一次。新打开的相同台账没有相符的前进记录。
  if (saved) cache.removeQueries({ queryKey: key(), exact: true });

  const interactions = ["pointerdown", "keydown", "wheel"] as const;
  function cancel(): void {
    pending = undefined;
    for (const type of interactions) document.removeEventListener(type, cancel, true);
  }
  onMounted(() => {
    if (pending) for (const type of interactions) document.addEventListener(type, cancel, true);
  });
  onBeforeUnmount(cancel);
  watch(() => route.fullPath, cancel, { flush: "sync" });
  watch(() => auth.user, cancel, { deep: true, flush: "sync" });
  watch(ready, (value) => {
    if (!value || !pending) return;
    const target = pending;
    cancel();
    if (document.activeElement !== document.body) return;
    const anchors = root.value?.querySelectorAll<HTMLAnchorElement>("a[data-ledger-return-link]");
    const link = Array.from(anchors ?? []).find((anchor) => anchor.getAttribute("href") === target);
    if (!link) return; // 重新读取后的本页没有原对象，不能定位到别的设备。
    link.focus({ preventScroll: true });
    link.scrollIntoView({ block: "nearest", inline: "nearest" });
  }, { flush: "post" });

  function remember(event: MouseEvent, target: string): void {
    if (route.path !== path || event.defaultPrevented || event.button !== 0
      || event.altKey || event.ctrlKey || event.metaKey || event.shiftKey) return;
    cache.setQueryData<ReturnAnchor>(key(), { listUrl: route.fullPath, target });
  }
  return { remember };
}
