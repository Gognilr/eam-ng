import { mount } from "@vue/test-utils";
import { expect, test } from "vitest";
import ImportRows from "@/modules/imports/components/ImportRows.vue";

test("AC-IMP-002：错误工作簿说明同时保留纠错回传与列数限制", async () => {
  const job = { rowIssues: [{ sheetName: "data", rowNumber: 3, columnKey: "name", message: "名称不能为空" }] };
  const rows = mount(ImportRows, { props: { job } });
  expect(rows.text()).not.toContain("无需删除");
  await rows.setProps({ job: { ...job, errorFileId: "fictional-error-workbook" } });
  expect(rows.text()).toContain("修正后可直接重新预校验，无需删除「错误原因」列");
  expect(rows.text()).toContain("若原表已有 512 个业务列，请用原模板重新预校验");
  expect(rows.text()).not.toContain("不要保留");
});
