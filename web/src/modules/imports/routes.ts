import type { RouteRecordRaw } from "vue-router";
import { importReceiptPathId } from "./receipt-link";
export const importsRoutes: RouteRecordRaw[] = [
  {
    path: "imports",
    name: "imports",
    component: () => import("./views/ImportWizardView.vue"),
    meta: { menuPath: "/imports", pageCode: "imports" },
  },
  {
    path: "imports/receipts/:id(" + importReceiptPathId + ")",
    name: "import-receipt",
    component: () => import("./views/ImportReceiptView.vue"),
    meta: { menuPath: "/imports", pageCode: "imports.job.detail" },
  },
];
