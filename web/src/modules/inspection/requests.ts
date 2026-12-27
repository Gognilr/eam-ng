import { inject, onScopeDispose, ref, shallowRef, watch, type InjectionKey } from "vue";
import { ApiError, errorMessage, httpStatus } from "@/api/problem";

export const inspectionAccessLost: InjectionKey<() => void> = Symbol("inspectionAccessLost");
export const pageSize = 20;

export function useInspectionRead<T, K>(
  selection: () => K | undefined,
  load: (selection: K, signal: AbortSignal) => Promise<T>,
  primary = true,
) {
  const data = shallowRef<T>();
  const failure = ref("");
  const busy = ref(false);
  const revision = ref(0);
  const accessLost = inject(inspectionAccessLost);
  watch(
    [selection, revision],
    ([selected], _previous, onCleanup) => {
      const controller = new AbortController();
      onCleanup(() => controller.abort());
      data.value = undefined;
      failure.value = "";
      busy.value = selected !== undefined;
      if (selected === undefined) return;
      void load(selected, controller.signal)
        .then((result) => {
          if (!controller.signal.aborted) data.value = result;
        })
        .catch((error: unknown) => {
          if (controller.signal.aborted) return;
          failure.value = errorMessage(error);
          if (primary && error instanceof ApiError && error.status === httpStatus.forbidden)
            accessLost?.();
        })
        .finally(() => {
          if (!controller.signal.aborted) busy.value = false;
        });
    },
    { immediate: true, flush: "sync" },
  );
  return {
    data,
    failure,
    busy,
    refresh: () => {
      revision.value += 1;
    },
  };
}

export function useInspectionWrite() {
  const busy = ref(false);
  const failure = ref("");
  const conflict = ref(false);
  const missing = ref(false);
  const accessLost = inject(inspectionAccessLost);
  let attempt: { fingerprint: string; key: string } | undefined;
  let controller: AbortController | undefined;
  let uncertain = false;
  onScopeDispose(() => controller?.abort());

  function reset() {
    failure.value = "";
    conflict.value = false;
    missing.value = false;
    attempt = undefined;
    uncertain = false;
  }

  async function submit<T>(
    command: unknown,
    send: (key: string, signal: AbortSignal) => Promise<T>,
    accepted: (result: T) => void,
  ) {
    if (busy.value || conflict.value) return;
    const fingerprint = JSON.stringify(command);
    if (uncertain && attempt?.fingerprint !== fingerprint) {
      failure.value = "上次操作回执未确认。请按原内容重试，或返回列表核对原件。";
      return;
    }
    const originalKey = attempt?.fingerprint === fingerprint ? attempt?.key : undefined;
    const key = originalKey ?? crypto.randomUUID();
    attempt = { fingerprint, key };
    const request = new AbortController();
    controller = request;
    busy.value = true;
    failure.value = "";
    try {
      const result = await send(key, request.signal);
      if (!request.signal.aborted) {
        attempt = undefined;
        uncertain = false;
        accepted(result);
      }
    } catch (error) {
      if (request.signal.aborted) return;
      failure.value = errorMessage(error);
      uncertain = !(error instanceof ApiError) || error.status >= httpStatus.internalServerError;
      if (error instanceof ApiError) {
        if (error.status === httpStatus.forbidden) accessLost?.();
        missing.value = error.status === httpStatus.notFound;
        if (
          error.status === httpStatus.notFound ||
          (error.status === httpStatus.conflict && error.problem?.code !== "INSP-002")
        ) {
          conflict.value = true;
        }
      }
    } finally {
      if (!request.signal.aborted) busy.value = false;
    }
  }
  return { busy, failure, conflict, missing, submit, reset };
}

export function actionsInclude(value: { availableActions?: string[] } | undefined, action: string) {
  return value?.availableActions?.includes(action) === true;
}

export function validVersion(value: number | undefined): value is number {
  return typeof value === "number" && Number.isSafeInteger(value) && value >= 0;
}
