import type { RouteRecordRaw } from "vue-router";

const id = ":id([0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12})";

export const equipmentRoutes: RouteRecordRaw[] = [
  {
    path: "asset/equipments",
    name: "asset-equipment-list",
    component: () => import("./views/AssetListView.vue"),
    props: { kind: "equipment" },
    meta: { menuPath: "/asset/equipments", pageCode: "asset.equipment.list" },
  },
  {
    path: "asset/equipments/" + id,
    name: "asset-equipment-detail",
    component: () => import("./views/EquipmentDetailView.vue"),
    meta: { menuPath: "/asset/equipments", pageCode: "asset.equipment.detail" },
  },
  {
    path: "asset/equipments/" + id + "/run-events",
    name: "asset.run-event.list",
    component: () => import("./views/RunEventList.vue"),
    meta: { menuPath: "/asset/equipments", pageCode: "asset.run-event.list" },
  },
];

export const changeRoutes: RouteRecordRaw[] = [
  {
    path: "asset/changes",
    name: "asset-change-list",
    component: () => import("./views/AssetListView.vue"),
    props: { kind: "change" },
    meta: { menuPath: "/asset/changes", pageCode: "asset.change.list" },
  },
  {
    path: "asset/changes/" + id,
    name: "asset-change-detail",
    component: () => import("./views/ChangeDetailView.vue"),
    meta: { menuPath: "/asset/changes", pageCode: "asset.change.detail" },
  },
];

export const verificationRoutes: RouteRecordRaw[] = [
  {
    path: "asset/verify-records",
    name: "asset-verification-review",
    component: () => import("./views/VerificationReviewView.vue"),
    meta: { pageCode: "asset.verification.list" },
  },
];
