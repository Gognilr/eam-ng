import { computed } from "vue";
import { flattenMenuTree } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";

export const verificationPath = "/asset/verify-records";
export const verificationLedgerPath = "/asset/equipments";
export const verificationApprovalPath = "/approval/todo";

export function useVerificationAccess() {
  const auth = useAuthStore();
  const paths = computed(() => new Set(flattenMenuTree(auth.user?.menus).map((menu) => menu.routePath)));
  const ledger = computed(() => paths.value.has(verificationLedgerPath));
  const approval = computed(() => paths.value.has(verificationApprovalPath));
  const allowed = computed(() => !!auth.user?.id && auth.can("asset:verify:review")
    && (ledger.value || approval.value || paths.value.has(verificationPath)));
  return { allowed, ledger, approval };
}
