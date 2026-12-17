import type { components } from "./generated/schema";
import { client, unwrap } from "./client";

export type EquipmentBasicsChange = Pick<components["schemas"]["EquipmentUpdateRequest"], "version" | "name" | "remark">;

export function readEquipmentBasics(id: string, signal: AbortSignal) {
  return client.GET("/api/v1/asset/equipments/{id}", {
    params: { path: { id } }, cache: "no-store", signal,
  }).then(unwrap);
}

export function saveEquipmentBasics(id: string, changes: EquipmentBasicsChange, signal: AbortSignal) {
  // Q-539/Q-542：只传实际变更的两个固定字段，不复制完整档案、模板参数或当前安装。
  const { version, name, remark } = changes;
  const body: EquipmentBasicsChange = { version };
  if (name !== undefined) body.name = name;
  if (remark !== undefined) body.remark = remark;
  return client.PUT("/api/v1/asset/equipments/{id}", {
    params: { path: { id } }, body, signal,
  }).then(unwrap);
}
