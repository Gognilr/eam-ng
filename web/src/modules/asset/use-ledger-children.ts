import { queryOptions } from "@tanstack/vue-query";
import { listLedgerNodes, type LedgerTreeKind } from "@/api/asset";
import { isAssetId } from "./use-ledger-filters";

// 树与机组共用同一层的读取和校验，不为寻找同组位号递归展开其他分支。
export function ledgerChildren(kind: LedgerTreeKind, parentId?: string) {
  return queryOptions({
    queryKey: ["asset", "ledger-tree", kind, parentId] as const,
    queryFn: async ({ signal }) => {
      const rows = await listLedgerNodes(kind, parentId, signal);
      const seen = new Set<string>();
      return rows.map((row) => {
        if (!isAssetId(row.id) || (row.parentId ?? undefined) !== parentId
          || row.id === parentId || seen.has(row.id)) {
          throw new Error("未能核对层级，请重新读取。");
        }
        seen.add(row.id);
        return { ...row, id: row.id };
      });
    },
    staleTime: 0,
  });
}
