import type { components } from "./generated/schema";
import { client, unwrap } from "./client";

export type SpecialEquipmentRegistration = components["schemas"]["SpecialRegistrationRef"];

export function getSpecialEquipmentRegistration(id: string): Promise<SpecialEquipmentRegistration> {
  return client.GET("/api/v1/asset/equipments/{id}/special-reg", { params: { path: { id } } }).then(unwrap);
}
