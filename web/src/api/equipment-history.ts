import type { components } from "./generated/schema";
import { assetPageSize } from "./asset";
import { client, unwrap } from "./client";

// WP-2.8 W03：安装记录必须从实物设备下读取，不能用位号或位置反查替代。
export function getEquipmentInstallations(id: string, page: number, installationId?: string) {
  return client.GET("/api/v1/asset/equipments/{id}/installations", {
    params: { path: { id }, query: { page, size: assetPageSize, installationId } },
  }).then(unwrap);
}

export function getCriticalityHistory(id: string, page: number, signal: AbortSignal) {
  return client.GET("/api/v1/asset/equipments/{id}/criticality", {
    params: { path: { id }, query: { page, size: assetPageSize } },
    signal, cache: "no-store",
  }).then(unwrap);
}

export function voidEquipmentEvent(
  equipmentId: string, eventId: string, body: components["schemas"]["EquipmentEventVoidRequest"],
) {
  return client.POST("/api/v1/asset/equipments/{id}/events/{eventId}/actions/void", {
    params: { path: { id: equipmentId, eventId } }, body,
  }).then(unwrap);
}
