import { assetPageSize } from "./asset";
import { client, unwrap } from "./client";

// WP-2.8 W03：安装记录必须从实物设备下读取，不能用位号或位置反查替代。
export function getEquipmentInstallations(id: string, page: number, installationId?: string) {
  return client.GET("/api/v1/asset/equipments/{id}/installations", {
    params: { path: { id }, query: { page, size: assetPageSize, installationId } },
  }).then(unwrap);
}
