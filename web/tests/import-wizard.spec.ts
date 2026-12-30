import { QueryClient, VueQueryPlugin } from "@tanstack/vue-query";
import { flushPromises, mount, type VueWrapper } from "@vue/test-utils";
import ElementPlus, { ElOption, ElSelect } from "element-plus";
import { createMemoryHistory, createRouter } from "vue-router";
import { createPinia } from "pinia";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { importsRoutes } from "@/modules/imports/routes";
import { listDictionaries } from "@/api/attr";
import { ApiError } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";
import { downloadFile, uploadFile } from "@/api/client";
import {
  confirmImport, submitImportReview, createImport, importClasses, importDefinitions, importJob, type ImportJob,
} from "@/api/imports";
import ImportWizardView from "@/modules/imports/views/ImportWizardView.vue";

vi.mock("@/api/attr", () => ({ listDictionaries: vi.fn() }));
vi.mock("@/api/client", () => ({ downloadFile: vi.fn(), uploadFile: vi.fn() }));
vi.mock("@/api/imports", () => ({
  importClasses: vi.fn(), importDefinitions: vi.fn(), createImport: vi.fn(),
  confirmImport: vi.fn(), submitImportReview: vi.fn(), importJob: vi.fn(),
}));

const equipment = "T07_EQUIPMENT";
const criticality = "T12_CRITICALITY";
const registration = "T09_SPECIAL_REGISTRATION";
const modeFields = [
  { code: "mode", name: "导入方式", type: "CODE", required: true },
  { code: "batchCode", name: "T07 建库批次", type: "TEXT", required: false },
] as const;
const preview = {
  id: "job-a", defCode: equipment, status: "VALIDATED", statusName: "预校验完成", version: 7,
  totalRows: 2, errorRows: 0, predictedCreated: 1, predictedUpdated: 0, predictedReplayed: 1,
  createdRows: 0, updatedRows: 0, failedRows: 0, replayedRows: 0,
  availableActions: [{ code: "confirm" }], rowIssues: [],
  preview: [
    { sheetName: "data", rowNumber: 3, values: { tagNo: "P-101", template_v1: "内部标记" } },
    { sheetName: "data", rowNumber: 4, values: { tagNo: "P-102", "attr.flow": "27" } },
  ],
} satisfies ImportJob;

let auth: ReturnType<typeof useAuthStore>;
let app: VueWrapper;
let cache: QueryClient;

function button(label: string) {
  return app.findAll("button").find((control) => control.text() === label);
}

async function click(label: string) {
  const control = button(label);
  expect(control?.attributes("disabled"), label).toBeUndefined();
  if (!control) throw new Error("找不到操作：" + label);
  await control.trigger("click");
  await flushPromises();
}

async function choose(def: string) {
  app.getComponent(ElSelect).vm.$emit("update:modelValue", def);
  await flushPromises();
}

async function file(name: string, selector = "导入工作簿") {
  const input = app.get('input[aria-label="' + selector + '"]');
  Object.defineProperty(input.element, "files", {
    configurable: true, value: [new File(["示例"], name)],
  });
  await input.trigger("change");
}

async function initial() {
  await choose(equipment);
  for (const [label, value] of [["专业分类", "root"], ["设备大类", "group"], ["设备子类", "pump"]] as const) {
    const selector = 'select[aria-label="' + label + '"]';
    await vi.waitFor(() => expect(app.get(selector).text()).toContain(value));
    await app.get(selector).setValue(value);
    await flushPromises();
  }
  await app.get('input[value="INITIAL"]').setValue(true);
  await app.get('input[aria-label="建库批次"]').setValue("模拟-01");
  await file("初始.xlsx");
}

beforeEach(async () => {
  vi.resetAllMocks();
  vi.mocked(importDefinitions).mockResolvedValue([
    { code: equipment, name: "设备", params: [
      { code: "classId", type: "UUID", required: true }, { code: "mode", required: true }, { code: "batchCode" },
    ] },
    { code: criticality, name: "设备关键性评估", params: [...modeFields] },
    { code: registration, name: "特种设备登记", params: [
      { code: "kindCode", name: "特种设备种类", type: "CODE", required: true }, ...modeFields,
    ] },
    { code: "T03_QUAL", name: "资格", attachmentCategories: ["CERT"] },
  ]);
  vi.mocked(importClasses).mockImplementation(async (parentId) => {
    const id = parentId === "group" ? "pump" : parentId === "root" ? "group" : "root";
    const level = id === "pump" ? 3 : id === "group" ? 2 : 1;
    return [
      { id, parentId, name: id, level, enabled: true },
      { id: "disabled", name: "已停用分类", parentId, level, enabled: false },
    ];
  });
  vi.mocked(uploadFile).mockResolvedValue({ id: "source" });
  vi.mocked(createImport).mockResolvedValue(preview);
  cache = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  const pinia = createPinia();
  vi.mocked(listDictionaries).mockResolvedValue([
    { code: "SE_CATALOG", items: [{ code: "DEMO", name: "虚构种类", enabled: true }] },
  ]);
  auth = useAuthStore(pinia);
  auth.setUser({ id: "00000000-0000-4000-8000-000000000401", username: "虚构导入人" });
  app = mount(ImportWizardView, {
    global: { plugins: [pinia, createRouter({ history: createMemoryHistory(), routes: [{ path: "/", children: importsRoutes }] }), ElementPlus, [VueQueryPlugin, { queryClient: cache }]] },
  });
  await flushPromises();
  await vi.waitFor(() => expect(app.findComponent(ElSelect).exists()).toBe(true));
});

afterEach(() => {
  app.unmount();
  cache.clear();
});

describe("设备导入向导", () => {
  it("AC-IMP-002 Q-670：按工作表和行号对照原输入，刷新撤权后移除原值与下载", async () => {
    await initial();
    const message = "现位号 P-201，当前版本 8。请重新下载维护模板并重新预校验。";
    vi.mocked(createImport).mockResolvedValueOnce({
      ...preview, errorRows: 1, errorFileId: "err", availableActions: [],
      preview: [
        { sheetName: "甲", rowNumber: 3, values: { tagNo: "P-999", equipCode: "EQ0000999", version: 7 } },
        { sheetName: "乙", rowNumber: 3, values: { tagNo: "P-101", equipCode: "EQ0000001", version: 0 } },
      ],
      rowIssues: [{ sheetName: "乙", rowNumber: 3, columnKey: "version", message }],
    });
    await click("预校验");
    const detail = app.get('[aria-label="导入问题明细"]');
    expect(detail.text()).toContain("原表");
    expect(detail.text()).toContain("P-101");
    expect(detail.text()).toContain("EQ0000001");
    expect(detail.text()).toContain("版本 0");
    expect(detail.text()).not.toContain("P-999");
    expect(detail.text()).toContain(message);
    expect(app.text()).toContain("实时差异");
    expect(button("确认导入")).toBeUndefined();
    vi.mocked(importJob).mockResolvedValueOnce({
      ...preview, errorRows: 1, availableActions: [], preview: [],
      rowIssues: [{ sheetName: "乙", rowNumber: 3, columnKey: "version", message: "请核对原表和查看范围" }],
    });
    await click("刷新任务");
    expect(app.text()).toContain("请核对原表和查看范围");
    expect(app.text()).not.toMatch(/P-101|P-201|EQ0000001|版本 8/);
    expect(button("下载错误行")).toBeUndefined();
    expect(confirmImport).not.toHaveBeenCalled();
  });

  it("Q-593：原批重试先展示回读数，换文件、模式或上级分类立即撤销旧确认", async () => {
    await initial();
    expect(app.text()).not.toContain("已停用分类");
    await click("下载模板");
    const url = new URL(vi.mocked(downloadFile).mock.calls[0]![0], "https://example.invalid");
    expect(Object.fromEntries(url.searchParams)).toEqual({ mode: "INITIAL", classId: "pump", batchCode: "模拟-01" });
    await click("预校验");
    expect(createImport).toHaveBeenCalledWith({
      defCode: equipment, sourceFileId: "source", attachments: [],
      params: { mode: "INITIAL", classId: "pump", batchCode: "模拟-01" },
    });
    expect(app.text()).toContain("原样回读");
    expect(app.text()).toContain("P-101");
    expect(app.text()).toContain("27");
    expect(app.text()).not.toContain("template_v1");
    expect(app.text()).not.toContain("内部标记");
    await click("确认导入");
    expect(confirmImport).not.toHaveBeenCalled();
    expect(app.text()).toContain("初始.xlsx");
    await file("替换.xlsx");
    expect(button("确认写入")).toBeUndefined();
    expect(button("确认导入")).toBeUndefined();
    await click("预校验");
    await app.get('input[value="UPDATE"]').setValue(true);
    expect(button("确认导入")).toBeUndefined();
    expect(app.find('input[aria-label="建库批次"]').exists()).toBe(false);
    expect(button("预校验")?.attributes("disabled")).toBeDefined();
    await file("维护.xlsx");
    await click("预校验");
    expect(createImport).toHaveBeenLastCalledWith(expect.objectContaining({ params: { mode: "UPDATE", classId: "pump" } }));
    await app.get('select[aria-label="专业分类"]').setValue("");
    expect(button("确认导入")).toBeUndefined();
    expect(button("下载模板")?.attributes("disabled")).toBeDefined();
  });

  it("AC-IMP-002：错误行可以在预览范围外，显示准确行列和原因，支持下载及新任务预校验", async () => {
    await initial();
    vi.mocked(createImport).mockResolvedValueOnce({
      ...preview, totalRows: 140, errorRows: 30, errorFileId: "err", availableActions: [],
      rowIssues: [{ sheetName: "泵表", rowNumber: 123, columnKey: "tagNo", message: "安装已变化" }],
    });
    await click("预校验");
    expect(button("确认导入")).toBeUndefined();
    expect(app.text()).toContain("泵表");
    expect(app.text()).toContain("123");
    expect(app.text()).toContain("位号");
    expect(app.text()).toContain("安装已变化");
    await click("下载错误行");
    expect(downloadFile).toHaveBeenCalledWith("/api/v1/imports/jobs/job-a/errors", expect.any(String),
      expect.objectContaining({ signal: expect.any(AbortSignal), stillCurrent: expect.any(Function), validate: expect.any(Function) }));
    await file("修正.xlsx");
    vi.mocked(createImport).mockResolvedValueOnce({ ...preview, id: "job-b", availableActions: [] });
    await click("预校验");
    expect(app.text()).not.toContain("安装已变化");
    expect(button("确认导入")).toBeUndefined();
    expect(createImport).toHaveBeenCalledTimes(2);
  });

  it("按服务端动作送审核对，返回编号后回读预览且不触发正式写入", async () => {
    await initial();
    vi.mocked(createImport).mockResolvedValueOnce({ ...preview, availableActions: [{ code: "submit-review" }] });
    vi.mocked(submitImportReview).mockResolvedValueOnce(["review-a"]);
    vi.mocked(importJob).mockResolvedValueOnce(preview);
    await click("预校验");
    expect(button("确认导入")).toBeUndefined();
    await click("提交设备组核对");
    expect(submitImportReview).toHaveBeenCalledWith("job-a", 7);
    expect(importJob).toHaveBeenCalledWith("job-a");
    expect(confirmImport).not.toHaveBeenCalled();
    expect(app.text()).toContain("已送审");
    expect(button("提交设备组核对")).toBeUndefined();
  });

  it("版本冲突只回读原任务，不重发；部分失败区分已提交、原样回读与未提交", async () => {
    await initial();
    await click("预校验");
    await click("确认导入");
    await click("返回核对");
    expect(confirmImport).not.toHaveBeenCalled();
    await click("确认导入");
    vi.mocked(confirmImport).mockRejectedValueOnce(new ApiError(409, { detail: "任务版本已变" }));
    await click("确认写入");
    expect(confirmImport).toHaveBeenCalledWith("job-a", 7);
    expect(app.text()).toContain("任务版本已变");
    expect(button("确认导入")).toBeUndefined();
    vi.mocked(importJob).mockResolvedValueOnce({
      ...preview, status: "FAILED", statusName: "失败", version: 9, totalRows: 501,
      createdRows: 499, replayedRows: 1, failedRows: 1, availableActions: [],
      rowIssues: [{ sheetName: "data", rowNumber: 503, columnKey: "version", message: "确认前发生调拨" }],
    });
    await click("刷新任务");
    expect(importJob).toHaveBeenCalledWith("job-a");
    expect(app.text()).toContain("499");
    expect(app.text()).toContain("未提交");
    expect(app.text()).toContain("确认前发生调拨");
    expect(confirmImport).toHaveBeenCalledTimes(1);
    expect(button("确认导入")).toBeUndefined();
  });

  it("确认成功后按回执下载；权限撤回时不继续展示先前的预览和回执", async () => {
    await initial();
    await click("预校验");
    vi.mocked(confirmImport).mockResolvedValueOnce({
      ...preview, status: "DONE", statusName: "已完成", availableActions: [], resultFileId: "out",
      version: 9, createdRows: 1, replayedRows: 1,
    });
    await click("确认导入");
    await click("确认写入");
    await click("下载结果");
    expect(downloadFile).toHaveBeenCalledWith("/api/v1/file/files/out/content", expect.any(String),
      expect.objectContaining({ signal: expect.any(AbortSignal), stillCurrent: expect.any(Function), validate: expect.any(Function) }));
    vi.mocked(importJob).mockRejectedValueOnce(new ApiError(403, { detail: "没有操作权限" }));
    await click("刷新任务");
    expect(app.text()).toContain("没有操作权限");
    expect(app.text()).not.toContain("P-101");
    expect(button("下载结果")).toBeUndefined();
  });

  it("服务器未给完整写入计划或模板过期时，不能沿用旧确认", async () => {
    await initial();
    vi.mocked(createImport).mockResolvedValueOnce({ ...preview, predictedUpdated: undefined });
    await click("预校验");
    expect(button("确认导入")?.attributes("disabled")).toBeDefined();
    vi.mocked(createImport).mockRejectedValueOnce(new ApiError(422, { code: "IMP-001", detail: "模板不符" }));
    await click("预校验");
    expect(app.text()).toContain("重新下载模板");
    expect(button("确认导入")).toBeUndefined();
    expect(confirmImport).not.toHaveBeenCalled();
  });

  it("原有非设备定义仍使用服务端附件分类，不额外读取设备分类", async () => {
    await choose("T03_QUAL");
    await file("资格.xlsx");
    await file("附件.pdf", "导入行附件");
    vi.mocked(uploadFile).mockResolvedValueOnce({ id: "sheet" }).mockResolvedValueOnce({ id: "attachment" });
    vi.mocked(createImport).mockResolvedValueOnce({ ...preview, defCode: "T03_QUAL" });
    await click("预校验");
    expect(importClasses).not.toHaveBeenCalled();
    expect(createImport).toHaveBeenCalledWith({
      defCode: "T03_QUAL", sourceFileId: "sheet", params: {},
      attachments: [{ fileId: "attachment", category: "CERT" }],
    });
  });
});

const assessment = {
  ...preview, defCode: criticality,
  preview: [{ sheetName: "评估", rowNumber: 3, values: {
    equipmentVersion: 0, tagNo: "P-117", equipCode: "EQ0000117", assessorEmpNo: "0009",
    assessmentDate: "2026-12-01", sScore: 5, template_demo: "内部标记",
  } }],
} satisfies ImportJob;

async function appendAssessment(job: ImportJob = assessment) {
  await choose(criticality);
  await app.get('input[value="UPDATE"]').setValue(true);
  await file("追加.xlsx");
  vi.mocked(createImport).mockResolvedValueOnce(job);
  await click("预校验");
}

describe("AC-ASSET-004/006 T12 设备关键性评估", () => {
  it("本人同批首建复用原批次，切换追加清除批次、工作簿及确认", async () => {
    await choose(criticality);
    await app.get('input[value="INITIAL"]').setValue(true);
    expect(button("下载模板")?.attributes("disabled")).toBeDefined();
    expect(app.text()).toContain("本人同批 T07");
    expect(app.text()).toContain("编码和版本留空");
    await app.get('input[aria-label="建库批次"]').setValue("原批-1");
    await click("下载模板");
    expect(downloadFile).toHaveBeenCalledWith("/api/v1/imports/defs/T12_CRITICALITY/template?mode=INITIAL&batchCode="
      + encodeURIComponent("原批-1"), expect.any(String), expect.anything());
    await file("首建.xlsx");
    vi.mocked(createImport).mockResolvedValueOnce({ ...preview, defCode: criticality });
    await click("预校验");
    expect(createImport).toHaveBeenCalledWith({
      defCode: criticality, sourceFileId: "source", params: { mode: "INITIAL", batchCode: "原批-1" }, attachments: [],
    });
    await click("确认导入");
    expect(app.get('[aria-label="确认写入范围"]').text()).toContain("原批-1");
    await app.get('input[value="UPDATE"]').setValue(true);
    expect(button("确认写入")).toBeUndefined();
    expect(button("预校验")?.attributes("disabled")).toBeDefined();
    expect(importClasses).not.toHaveBeenCalled();
    await click("下载模板");
    expect(downloadFile).toHaveBeenLastCalledWith("/api/v1/imports/defs/T12_CRITICALITY/template?mode=UPDATE",
      expect.any(String), expect.anything());
    expect(confirmImport).not.toHaveBeenCalled();
  });

  it("只显示返回的原表、问题、动作，按表名和原行号取版本，撤回可见性后清掉原值", async () => {
    await appendAssessment({
      ...assessment, errorRows: 1, availableActions: [], errorFileId: "bad",
      rowIssues: [{ sheetName: "评估", rowNumber: 3, columnKey: "equipmentVersion", message: "请核对原设备" },
        { sheetName: "另表", rowNumber: 3, columnKey: "assessmentDate", message: "请核对日期" }],
    });
    expect(createImport).toHaveBeenCalledWith({
      defCode: criticality, sourceFileId: "source", params: { mode: "UPDATE" }, attachments: [],
    });
    const rows = app.get('[aria-label="导入问题明细"]').findAll("tbody tr");
    expect(rows[0]?.text()).toContain("设备版本");
    expect(rows[0]?.text()).toContain("版本 0");
    expect(rows[1]?.text()).not.toContain("P-117");
    expect(app.get('[aria-label="工作簿预览"]').text()).toContain("评估人工号");
    expect(app.text()).toContain("0009");
    expect(app.text()).not.toMatch(/内部标记|A级|A 级/);
    expect(button("确认导入")).toBeUndefined();
    await click("下载错误行");
    vi.mocked(importJob).mockResolvedValueOnce({ ...assessment, errorRows: 1, availableActions: [], preview: [] });
    await click("刷新任务");
    expect(app.text()).not.toMatch(/P-117|0009|请核对原设备/);
    expect(button("下载错误行")).toBeUndefined();
    expect(confirmImport).not.toHaveBeenCalled();
  });

  it("确认丢响应使旧台账、档案和历史失效，原任务部分成功仅回读，重传不自动确认", async () => {
    const keys = [["asset", "list", "equipment"], ["asset", "equipment", "pump"], ["asset", "equipment", "pump", "timeline"]];
    for (const key of keys) cache.setQueryData(key, "旧值");
    await appendAssessment();
    await click("确认导入");
    expect(app.get('[aria-label="确认写入范围"]').text()).toContain("追加评估");
    vi.mocked(confirmImport).mockRejectedValueOnce(new TypeError());
    await click("确认写入");
    for (const key of keys) expect(cache.getQueryState(key)?.isInvalidated).toBe(true);
    expect(button("确认导入")).toBeUndefined();
    vi.mocked(importJob).mockResolvedValueOnce({
      ...assessment, status: "FAILED", statusName: "失败", availableActions: [],
      totalRows: 501, createdRows: 499, replayedRows: 1, failedRows: 1,
    });
    await click("刷新任务");
    expect(app.text()).toContain("499");
    expect(app.text()).toContain("评估历史");
    await file("修正.xlsx");
    vi.mocked(createImport).mockResolvedValueOnce({ ...assessment, id: "other", availableActions: [] });
    await click("预校验");
    expect(button("确认导入")).toBeUndefined();
    expect(confirmImport).toHaveBeenCalledExactlyOnceWith("job-a", 7);
  });

  it("切换授权时丢弃迟到的预览，定义按新授权重读", async () => {
    let finish!: (job: ImportJob) => void;
    vi.mocked(createImport).mockReturnValueOnce(new Promise((resolve) => { finish = resolve; }));
    await appendAssessment();
    expect(createImport).toHaveBeenCalledTimes(1);
    vi.mocked(importDefinitions).mockResolvedValue([]);
    auth.setUser({ id: "operator-b", permissions: [] });
    finish(assessment);
    await flushPromises();
    await vi.waitFor(() => expect(app.text()).toContain("没有可用的导入定义"));
    expect(app.text()).not.toContain("P-117");
    expect(button("确认导入")).toBeUndefined();
  });

  it("同一账号授权变更重取定义，缺少批次参数时不凭旧定义生成模板", async () => {
    await appendAssessment();
    await click("确认导入");
    vi.mocked(importDefinitions).mockResolvedValue([{ code: criticality, params: [modeFields[0]] }]);
    auth.setUser({ id: "00000000-0000-4000-8000-000000000401", permissions: [] });
    await vi.waitFor(() => expect(importDefinitions).toHaveBeenCalledTimes(2));
    await flushPromises();
    await choose(criticality);
    expect(app.text()).toContain("评估模板参数不完整");
    expect(button("确认写入")).toBeUndefined();
    expect(button("下载模板")?.attributes("disabled")).toBeDefined();
    expect(app.text()).not.toContain("P-117");
    expect(confirmImport).not.toHaveBeenCalled();
  });

  it("切换到 T09 沿用定义中的种类和参数，不带入评估数据", async () => {
    await appendAssessment();
    await choose(registration);
    expect(app.text()).not.toContain("P-117");
    await vi.waitFor(() => expect(listDictionaries).toHaveBeenCalledOnce());
    await flushPromises();
    const [, kind, mode] = app.findAllComponents(ElSelect);
    expect(kind!.props("disabled")).toBe(false);
    expect(kind!.findAllComponents(ElOption).map(item => item.props("value"))).toContain("DEMO");
    kind!.vm.$emit("update:modelValue", "DEMO");
    expect(mode!.findAllComponents(ElOption).map(item => item.props("value"))).toContain("UPDATE");
    mode!.vm.$emit("update:modelValue", "UPDATE");
    await flushPromises();
    await file("登记.xlsx");
    vi.mocked(createImport).mockResolvedValueOnce({ ...preview, defCode: registration });
    await click("预校验");
    expect(createImport).toHaveBeenLastCalledWith({
      defCode: registration, sourceFileId: "source", params: { mode: "UPDATE", kindCode: "DEMO" }, attachments: [],
    });
    expect(confirmImport).not.toHaveBeenCalled();
  });
});
