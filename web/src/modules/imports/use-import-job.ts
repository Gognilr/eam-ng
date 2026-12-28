import { onBeforeUnmount, ref, shallowRef, watch, type Ref } from "vue";
import { useQueryClient } from "@tanstack/vue-query";
import { confirmImport, submitImportReview, createImport, importJob, type ImportJob } from "@/api/imports";
import { downloadFile, uploadFile } from "@/api/client";
import { ApiError, errorMessage } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";
import { requireImportWorkbook } from "./workbook-download";

export const criticalityDefinition = "T12_CRITICALITY";
export const equipmentDefinition = "T07_EQUIPMENT";

type ImportInput = {
  defCode: string;
  params: Record<string, string>;
  workbook?: File;
  attachments: File[];
  category: string;
};
type Action = "template" | "validate" | "confirm" | "submit-review" | "refresh" | "errors" | "result";

export function useImportJob(input: Ref<ImportInput>, onConfirmStart: (id: string) => void) {
  const cache = useQueryClient();
  const auth = useAuthStore();
  const job = shallowRef<ImportJob>();
  const readbackId = ref("");
  const active = ref<Action>();
  const error = ref('');
  const reviewNote = ref('');
  const fields = ref<Record<string, string[]>>({});
  let generation = 0;
  let downloadController: AbortController | undefined;

  function reset(): void {
    generation++;
    downloadController?.abort();
    downloadController = undefined;
    job.value = undefined;
    readbackId.value = "";
    error.value = '';
    reviewNote.value = '';
    fields.value = {};
  }
  watch(input, reset, { flush: "sync", deep: true });
  onBeforeUnmount(reset);

  function fieldError(key: string): string | undefined {
    return (fields.value[key] ?? fields.value["params." + key])?.join("；");
  }

  async function perform(action: Action, task: (current: () => boolean) => Promise<void>) {
    if (active.value) return;
    active.value = action;
    error.value = '';
    reviewNote.value = '';
    fields.value = {};
    const started = generation;
    const current = () => generation === started;
    try {
      await task(current);
    } catch (failure) {
      if (!current()) return;
      if (failure instanceof ApiError) {
        fields.value = failure.problem?.errors ?? {};
        error.value = errorMessage(failure);
        // 读权限已失效时不再保留任务详情和下载入口，不推测范围外对象是否存在。
        if ([401, 403, 404].includes(failure.status)) {
          job.value = undefined;
          readbackId.value = "";
          if (input.value.defCode === criticalityDefinition) {
            error.value += " 请核对当前授权并刷新定义。若已发出确认，请先核对原回执和评估历史，勿重复提交。";
          }
        }
        if (failure.problem?.code === "IMP-001") {
          error.value += "。请按当前参数重新下载模板，保留原表头，从第 3 行填入数据。";
        }
      } else {
        error.value = failure instanceof TypeError ? "网络异常，请检查连接。" : errorMessage(failure);
      }
    } finally {
      active.value = undefined;
    }
  }

  function workbookDownload(action: "template" | "errors" | "result", url: string, name: string) {
    const recipient = auth.user;
    if (!recipient?.id) return;
    return perform(action, async (current) => {
      const controller = new AbortController();
      downloadController = controller;
      try {
        await downloadFile(url, name, {
          signal: controller.signal,
          stillCurrent: () => current() && auth.user === recipient,
          validate: requireImportWorkbook,
        });
      } finally {
        if (downloadController === controller) downloadController = undefined;
      }
    });
  }

  function template() {
    const { defCode, params } = input.value;
    const query = new URLSearchParams(params);
    return workbookDownload("template",
      "/api/v1/imports/defs/" + encodeURIComponent(defCode) + "/template?" + query,
      defCode + "-template.xlsx",
    );
  }

  function receive(response: ImportJob, expectedId?: string): void {
    if (!response.id || (expectedId && expectedId !== response.id) || response.defCode !== input.value.defCode) {
      throw new Error("任务与本次导入不一致，不能使用该结果。");
    }
    readbackId.value = "";
    job.value = response;
  }

  function validate() {
    const { defCode, params, workbook, attachments, category } = input.value;
    if (active.value || readbackId.value || !workbook) return;
    reset();
    return perform("validate", async (current) => {
      const source = await uploadFile(workbook, "IMPORT");
      if (!current()) return;
      if (!source.id) throw new Error("工作簿上传结果无效。");
      const uploaded = [];
      for (const file of attachments) {
        if (!category) throw new Error("请先选择附件分类。");
        const fileInfo = await uploadFile(file, category);
        if (!current()) return;
        if (!fileInfo.id) throw new Error("行附件上传结果无效。");
        uploaded.push({ fileId: fileInfo.id, category });
      }
      const response = await createImport({ defCode, sourceFileId: source.id, params, attachments: uploaded });
      if (current()) receive(response);
    });
  }

  // 发出确认后原预览不再可用。断网或版本冲突只允许读取原任务，不能自动重发确认。
  function update(action: "refresh" | "confirm" | "submit-review") {
    const id = job.value?.id ?? readbackId.value;
    const version = job.value?.version;
    const definition = input.value.defCode;
    const operator = auth.user;
    if (!id || active.value) return;
    if (action !== "refresh" && (version === undefined
      || !job.value?.availableActions?.some((item) => item.code === action))) return;
    if (action === "confirm") onConfirmStart(id);
    readbackId.value = id;
    job.value = undefined;
    return perform(action, async (current) => {
      try {
        if (action === "submit-review" && version !== undefined) {
          const ids = await submitImportReview(id, version);
          if (!current()) return;
          reviewNote.value = ids.length
            ? "已送审 " + ids.length + " 单，尚未写入设备台账。确认通过后请按原任务办理。"
            : "本次没有需要送审的变更。";
        }
        const response = action === "confirm" && version !== undefined
          ? await confirmImport(id, version) : await importJob(id);
        if (current()) receive(response, id);
      } finally {
        // 分批失败和确认响应丢失都可能已有写入，不能沿用缓存的台账或搜索。
        // 离开向导也可能完成写入。仅使原会话的查询失效，不接收迟到的任务内容。
        if ((definition === equipmentDefinition && current())
          || (operator === auth.user && (definition === criticalityDefinition ||
            ["T04_LOCATION", "T05_MANUFACTURER", "T06_MODEL", "T08_MACHINE_RELATION",
              "T09_SPECIAL_REGISTRATION", "T10_PIPELINE", "T13_BOM"].includes(definition)))) {
          for (const key of ["asset", "search", "command-search"]) {
            void cache.invalidateQueries({ queryKey: [key] });
          }
        }
      }
    });
  }

  function errors() {
    const id = job.value?.id;
    if (id && job.value?.errorFileId) {
      return workbookDownload("errors",
        "/api/v1/imports/jobs/" + encodeURIComponent(id) + "/errors", "import-errors.xlsx",
      );
    }
  }
  function result() {
    const file = job.value?.resultFileId;
    if (file) {
      return workbookDownload("result",
        "/api/v1/file/files/" + encodeURIComponent(file) + "/content", "import-result.xlsx",
      );
    }
  }

  return { job, active, error, reviewNote, fieldError, readbackId, template, validate, update, errors, result, reset };
}
