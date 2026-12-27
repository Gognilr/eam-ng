import { client, unwrap } from "@/api/client";
import { inspection, type CatalogQuery, type InspectionSchema as S } from "@/api/inspection";

export type ReferenceKind =
  | "person"
  | "class"
  | "location"
  | "area"
  | "unit"
  | "org"
  | "team"
  | "post"
  | "standard-equipment"
  | "route-equipment"
  | "checkpoint"
  | "task-route"
  | "plan-route"
  | "plan-group"
  | "switch";
export type Choice = {
  id: string;
  label: string;
  selectable: boolean;
  branch?: boolean;
  version?: number;
  ownerOrgId?: string;
  unitId?: string;
  layer?: S["CheckDefinition"]["layer"];
};
// hardcode-ok: B01 第三级子类是固定分类层次。
const subclassLevel = 3;
export type ReferencePage = { items: Choice[]; total: number };

export function label(code?: string, name?: string): string {
  return [code, name].filter(Boolean).join(" · ") || "未返回名称";
}

export function equipmentLabel(item: S["EquipmentChoice"]): string {
  return [item.equipCode, item.name, item.tagNo].filter(Boolean).join(" · ") || "未返回名称";
}

export function named(id?: string, text?: string): Choice | undefined {
  return id ? { id, label: text || "原引用（名称暂不可用）", selectable: true } : undefined;
}

function options<T>(rows: T[], map: (row: T) => Choice | undefined, total?: number): ReferencePage {
  const items = rows.map(map).filter((choice): choice is Choice => choice !== undefined);
  return { items, total: total ?? items.length };
}

export async function readReferences(
  kind: ReferenceKind,
  parentId: string | undefined,
  query: CatalogQuery,
  signal: AbortSignal,
): Promise<ReferencePage> {
  switch (kind) {
    case "person": {
      const page = await client.GET("/api/v1/org/persons", {
        signal, cache: "no-store", params: { query: { page: query.page, size: query.size, search: query.q, status: "ACTIVE", orgUnitId: parentId } },
      }).then(unwrap);
      return options(page.items ?? [], row => row.id
        ? { id: row.id, label: label(row.empNo, row.name), selectable: true } : undefined, page.total);
    }
    case "class":
      return options(await inspection.classes(parentId, signal), (row) =>
        row.id
          ? {
              id: row.id,
              label: label(row.code, row.name),
              selectable: row.level === subclassLevel,
              branch: row.level !== undefined && row.level < subclassLevel,
            }
          : undefined,
      );
    case "location":
    case "area":
    case "unit":
      return options(await inspection.locations(parentId, signal), (row) =>
        row.id
          ? {
              id: row.id,
              label: label(row.tagNo || row.code, row.name),
              selectable: row.status === "ACTIVE" && (kind === "location" || row.nodeType === kind.toUpperCase()),
              branch: kind === "location" || row.nodeType !== kind.toUpperCase(),
              ownerOrgId: row.effectiveOwnerOrgId,
            }
          : undefined,
      );
    case "org":
    case "team":
      return options(await inspection.orgs(signal), (row) =>
        row.id && (kind !== "team" || row.typeCode === "TEAM")
          ? {
              id: row.id,
              label: label(row.code, row.name),
              selectable: row.status === "ACTIVE",
            }
          : undefined,
      );
    case "post":
      if (!parentId) return { items: [], total: 0 };
      return options(await inspection.posts(parentId, signal), (row) =>
        row.id && row.orgUnitId === parentId
          ? {
              id: row.id,
              label: label(row.code, row.name),
              selectable: row.enabled === true,
            }
          : undefined,
      );
    case "standard-equipment":
    case "route-equipment": {
      const load =
        kind === "standard-equipment" ? inspection.standardEquipment : inspection.routeEquipment;
      const page = await load(query.page ?? 1, query.size ?? 20, signal);
      return options(
        page.items ?? [],
        (row) =>
          row.equipmentId
            ? {
                id: row.equipmentId,
                label: equipmentLabel(row),
                selectable: true,
              }
            : undefined,
        page.total,
      );
    }
    case "task-route": {
      const page = await inspection.routes(query, signal);
      return options(
        page.items ?? [],
        (row) =>
          row.id
            ? {
                id: row.id,
                label: label(row.code, row.name),
                selectable: true,
              }
            : undefined,
        page.total,
      );
    }
    case "checkpoint": {
      const page = await inspection.checkpoints({ ...query, enabled: true }, signal);
      return options(
        page.items ?? [],
        (row) =>
          row.id
            ? {
                id: row.id,
                label: label(row.code, row.name),
                version: row.version, selectable: true,
              }
            : undefined,
        page.total,
      );
    }
    case "plan-route":
    case "plan-group": {
      const page = await inspection.targets(
        kind === "plan-route" ? "ROUTE" : "OBJ_GROUP",
        query,
        signal,
      );
      return options(
        page.items ?? [],
        (row) =>
          row.id
            ? {
                id: row.id,
                label: label(row.code, row.name),
                selectable: true,
                version: row.version,
                ownerOrgId: row.ownerOrgId,
                layer: row.layer,
              }
            : undefined,
        page.total,
      );
    }
    case "switch":
      return options(await inspection.positionGroups(signal), (row) =>
        row.id
          ? {
              id: row.id,
              label: label(row.code, row.name),
              selectable: true,
              version: row.version,
              unitId: row.unitId,
            }
          : undefined,
      );
  }
}
