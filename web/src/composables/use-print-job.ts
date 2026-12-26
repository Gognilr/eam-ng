import { onBeforeUnmount } from "vue";
import { getPrintJob } from "@/api/print";

// PrintButton 与资产制签只共用本人任务查询。取消后迟到的响应不能更新下一批。
export function usePrintJob() {
  let timer: ReturnType<typeof setTimeout> | undefined;
  let generation = 0;
  function cancel() {
    generation++;
    clearTimeout(timer);
  }
  onBeforeUnmount(cancel);

  function poll(id: string, receive: (job: Awaited<ReturnType<typeof getPrintJob>>) => void,
    fail: (error: unknown) => void) {
    cancel();
    const current = generation;
    async function read() {
      try {
        const result = await getPrintJob(id);
        if (current !== generation) return;
        receive(result);
        // hardcode-ok: 沿用 PrintButton 的两秒轮询间隔。
        if (current === generation && result.status === "RUNNING")
          timer = setTimeout(() => void read(), 2000);
      } catch (error) {
        if (current === generation) fail(error);
      }
    }
    return read();
  }
  return { poll, cancel };
}
