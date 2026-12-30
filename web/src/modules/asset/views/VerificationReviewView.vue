<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, useId, watch } from "vue";
import { useQuery } from "@tanstack/vue-query";
import { assetPageSize } from "@/api/asset";
import {
  actOnVerification,
  listVerificationRecords,
  readVerificationRecord,
  type VerificationAction,
  type VerificationCommand,
  type VerificationRecord,
  type VerificationStatus,
} from "@/api/asset-verification";
import { ApiError, httpStatus } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";
import PageList from "@/components/PageList/PageList.vue";
import { formatDateTime } from "@/utils/date-time";
import VerificationPhotos from "../components/VerificationPhotos.vue";
import { labels } from "../master-application";
import { describeCode, techStates, useStates } from "../presentation";
import { isAssetId } from "../use-ledger-filters";
import {
  useVerificationAccess,
  verificationApprovalPath,
  verificationLedgerPath,
} from "../verification-access";

const auth = useAuthStore();
const { allowed, ledger, approval } = useVerificationAccess();
const filter = ref<VerificationStatus | "">("PENDING");
const page = ref(1);
const selected = ref<string>();
const epoch = ref(0);
const listVisit = ref(0);
const online = ref(navigator.onLine);
const visit = useId();
const notice = ref("");
const writing = ref(false);
let writeRequest: AbortController | undefined;
// 回执不明时禁止对同一版本重复提交，直到读取到新版本。
const uncertainVersions = new Map<string, number>();
const recordStatuses: Record<VerificationStatus, string> = {
  PENDING: "待专业复核",
  CONFIRMED: "已确认 · 仅记录差异",
  REJECTED: "核对已驳回",
  REFERRED: "已转交设备组审批",
  APPLIED: "已生效",
};
const results: Record<VerificationRecord["result"], string> = {
  MATCH: "一致",
  MISMATCH: "不一致",
  NOT_FOUND: "现场未找到",
  EXTRA: "多出设备",
};
const approvalStatuses = new Map([
  ["PENDING", "待设备组审批"],
  ["APPROVED", "已批准待本人办理"],
  ["RETURNED", "设备组已退回"],
  ["REJECTED", "设备组已驳回"],
  ["WITHDRAWN", "重要变更申请已撤回"],
]);
const receiptStatuses: Record<VerificationAction, ReadonlySet<VerificationStatus>> = {
  apply: new Set(["CONFIRMED", "REFERRED", "APPLIED"]),
  reject: new Set(["REJECTED"]),
  complete: new Set(["APPLIED"]),
  withdraw: new Set(["REFERRED"]),
};
function displayStatus(
  row: Pick<VerificationRecord, "status" | "approvalResult" | "appliedVersion">,
): string {
  if (row.status === "REFERRED")
    return approvalStatuses.get(row.approvalResult ?? "") ?? recordStatuses.REFERRED;
  if (row.status === "APPLIED" && row.appliedVersion == null) return "待核实写回结果";
  return recordStatuses[row.status] ?? "待核实状态";
}

const live = computed(() => allowed.value && online.value);
const readOptions = {
  gcTime: 0,
  staleTime: 0,
  retry: false,
  refetchOnWindowFocus: "always",
} as const;
const list = useQuery({
  ...readOptions,
  queryKey: computed(
    () =>
      [
        "asset",
        "verification-list",
        visit,
        epoch.value,
        listVisit.value,
        page.value,
        filter.value,
      ] as const,
  ),
  enabled: computed(() => live.value && !selected.value),
  queryFn: async ({ queryKey: [, , , session, revision, currentPage, status], signal }) => ({
    session,
    revision,
    currentPage,
    status,
    ...(await listVerificationRecords(currentPage, status || undefined, signal)),
  }),
});
const listData = computed(() => {
  const result = list.data.value;
  if (
    live.value &&
    !selected.value &&
    list.isSuccess.value &&
    !list.isFetching.value &&
    !list.isPaused.value &&
    result?.session === epoch.value &&
    result.revision === listVisit.value &&
    result.currentPage === page.value &&
    result.status === filter.value
  )
    return result;
  return undefined;
});
watch(listData, (result) => {
  if (!result || result.items.length || page.value === 1) return;
  const lastPage = Math.max(1, Math.ceil(result.total / assetPageSize));
  if (page.value > lastPage) page.value = lastPage;
});

const detail = useQuery({
  ...readOptions,
  queryKey: computed(
    () => ["asset", "verification-detail", visit, epoch.value, selected.value] as const,
  ),
  enabled: computed(() => live.value && !!selected.value),
  queryFn: async ({ queryKey: [, , , session, id], signal }) => {
    if (!id) throw new Error("请先选择核对单。");
    return { session, record: await readVerificationRecord(id, signal) };
  },
});
const record = computed(() => {
  const value = detail.data.value;
  if (
    live.value &&
    !writing.value &&
    detail.isSuccess.value &&
    !detail.isFetching.value &&
    !detail.isPaused.value &&
    value?.session === epoch.value &&
    value.record.id === selected.value
  )
    return value.record;
  return undefined;
});
const diffFields = ["name", "modelId", "serialNo", "useStatus", "techStatus"] as const;
const differences = computed(() =>
  diffFields.map((key) => {
    const previous = record.value?.original?.[key];
    const proposed = record.value?.proposed?.[key];
    const values = key === "useStatus" ? useStates : key === "techStatus" ? techStates : undefined;
    const display = (value: string) => (values ? describeCode(values, value) : value);
    return {
      key,
      label: key === "modelId" ? "型号标识" : labels[key],
      before: previous != null ? display(previous) : "未提供",
      after: proposed != null ? display(proposed) : "未提议",
    };
  }),
);

const intent = ref<VerificationAction>();
const comment = ref("");
// hardcode-ok: VerificationReviewParams 的意见字段上限。
const maxComment = 300;
type ReviewOption = { code: VerificationAction; title: string; requiresComment: boolean };
const options = computed(
  () =>
    record.value?.availableActions.flatMap<ReviewOption>((action) => {
      const code = action?.code;
      if (code !== "apply" && code !== "reject" && code !== "complete" && code !== "withdraw") return [];
      if ((code === "complete" || code === "withdraw") && !isAssetId(record.value?.reviewId)) return [];
      const title = action.label ?? action.name;
      if (!title) return [];
      return [
        { code, title, requiresComment: action.requiresComment === true || code === "reject" },
      ];
    }) ?? [],
);
const choice = computed(() => options.value.find((action) => action.code === intent.value));
const held = computed(() => {
  const row = record.value;
  return !!row && uncertainVersions.get(row.id) === row.version;
});
const canSend = computed(
  () =>
    !!choice.value &&
    !held.value &&
    (choice.value.code === "complete" ||
      ((!choice.value.requiresComment || !!comment.value.trim()) &&
        comment.value.trim().length <= maxComment)),
);

function clearIntent(): void {
  intent.value = undefined;
  comment.value = "";
}
watch(record, clearIntent, { flush: "sync" });
function choose(code: VerificationAction): void {
  if (writing.value || held.value || !options.value.some((action) => action.code === code)) return;
  clearIntent();
  intent.value = code;
}

function leaveDetail(): void {
  writeRequest?.abort();
  writeRequest = undefined;
  writing.value = false;
  clearIntent();
  notice.value = "";
  listVisit.value++;
  selected.value = undefined;
}

watch(
  () => auth.user,
  () => {
    epoch.value++;
    leaveDetail();
    uncertainVersions.clear();
    filter.value = "PENDING";
    page.value = 1;
  },
  { deep: true, flush: "sync" },
);
function disconnect(): void {
  online.value = false;
  epoch.value++;
  writeRequest?.abort();
  writeRequest = undefined;
  writing.value = false;
  notice.value = "";
}
function reconnect(): void {
  online.value = true;
}
function restorePage(event: PageTransitionEvent): void {
  if (event.persisted) online.value = navigator.onLine;
}
onMounted(() => {
  window.addEventListener("offline", disconnect);
  window.addEventListener("online", reconnect);
  window.addEventListener("pagehide", disconnect);
  window.addEventListener("pageshow", restorePage);
});
onBeforeUnmount(() => {
  window.removeEventListener("offline", disconnect);
  window.removeEventListener("online", reconnect);
  window.removeEventListener("pagehide", disconnect);
  window.removeEventListener("pageshow", restorePage);
  writeRequest?.abort();
  writeRequest = undefined;
});

function openDetail(id: string): void {
  if (listData.value?.items.some((item) => item.id === id) && isAssetId(id)) {
    notice.value = "";
    selected.value = id;
  }
}
function changeFilter(event: Event): void {
  const value = (event.target as HTMLSelectElement).value;
  if (value === "" || Object.hasOwn(recordStatuses, value)) {
    filter.value = value as typeof filter.value;
    page.value = 1;
  }
}
function isHidden(error: unknown): boolean {
  return (
    error instanceof ApiError &&
    (error.status === httpStatus.forbidden || error.status === httpStatus.notFound)
  );
}
function recheckAfterPhotoDenial(): void {
  notice.value = "照片不可查看，请以重新读取的核对单为准。";
  void detail.refetch();
}

async function submit(): Promise<void> {
  const row = record.value;
  const action = choice.value?.code;
  if (writing.value || !row || !action || !canSend.value) return;
  const { id, version } = row;
  let command: VerificationCommand;
  if (action === "complete" || action === "withdraw") {
    if (!isAssetId(row.reviewId)) return;
    command = { action, body: { version, reviewId: row.reviewId } };
  } else {
    command = { action, body: { version, comment: comment.value.trim() || undefined } };
  }
  const request = new AbortController();
  writeRequest = request;
  const stillCurrent = () =>
    writeRequest === request && !request.signal.aborted && live.value && selected.value === id;
  uncertainVersions.set(id, version);
  writing.value = true;
  notice.value = "";
  clearIntent();
  try {
    let receipt: VerificationRecord | undefined;
    try {
      receipt = await actOnVerification(id, command, request.signal);
    } catch (error) {
      if (!stillCurrent()) return;
      if (isHidden(error)) {
        uncertainVersions.delete(id);
        leaveDetail();
        notice.value = "原单已不可办理，已返回列表重新读取。";
        return;
      }
      if (error instanceof ApiError && error.status === httpStatus.conflict) {
        uncertainVersions.delete(id);
        notice.value = "核对依据或版本已变化，请查看重查结果。";
        // hardcode-ok: HTTP 4xx 是明确的客户端错误响应，与未收到回执区分。
      } else if (
        error instanceof ApiError &&
        error.status >= httpStatus.badRequest &&
        error.status < httpStatus.internalServerError
      ) {
        uncertainVersions.delete(id);
        notice.value = "服务端拒绝了本次办理，请查看重查结果。";
      }
    }
    if (!stillCurrent()) return;
    // 只使用原单 GET 的当前结果渲染，写入回执用于核对同一单和同一版本。
    const readback = await detail.refetch();
    if (!stillCurrent()) return;
    const latest = readback.isSuccess ? readback.data?.record : undefined;
    if (latest && latest.id === id && latest.version > version) uncertainVersions.delete(id);
    if (isHidden(readback.error)) {
      leaveDetail();
      notice.value = "原单已不可查看，已返回列表重新读取。";
      return;
    }
    if (
      receipt?.id === id &&
      receipt.version > version &&
      receiptStatuses[action].has(receipt.status) &&
      (action !== "withdraw" || (receipt.approvalResult === "WITHDRAWN" && latest?.approvalResult === "WITHDRAWN")) &&
      (receipt.status !== "APPLIED" || receipt.appliedVersion != null) &&
      latest &&
      latest.id === id &&
      receipt.version === latest.version &&
      receipt.status === latest.status &&
      receipt.appliedVersion === latest.appliedVersion
    ) {
      notice.value = "已读取本次办理结果。";
    } else if (!notice.value) {
      notice.value = "未收到可确认的办理回执，请以重查结果为准。";
    }
  } finally {
    if (writeRequest === request) {
      writeRequest = undefined;
      writing.value = false;
    }
  }
}
</script>

<template>
  <section
    class="tool-page"
    data-page-code="asset.verification.list"
  >
    <nav
      class="tool-toolbar"
      aria-label="返回入口"
    >
      <router-link to="/">
        工作台
      </router-link>
      <router-link
        v-if="ledger"
        :to="verificationLedgerPath"
      >
        设备台账
      </router-link>
      <router-link
        v-if="approval"
        :to="verificationApprovalPath"
      >
        审批工作台
      </router-link>
    </nav>
    <p
      v-if="notice && allowed"
      role="status"
    >
      {{ notice }}
    </p>
    <PageList
      v-if="!selected"
      title="现场核对复核"
      :page="page"
      :page-size="assetPageSize"
      :total="listData?.total ?? 0"
      @page-change="page = $event"
    >
      <template #toolbar>
        <el-button
          v-if="live"
          :loading="list.isFetching.value"
          @click="list.refetch()"
        >
          刷新列表
        </el-button>
      </template>
      <template #filters>
        <label v-if="allowed">
          核对状态
          <select
            :value="filter"
            aria-label="核对状态"
            @change="changeFilter"
          >
            <option value="">全部</option>
            <option
              v-for="(label, status) in recordStatuses"
              :key="status"
              :value="status"
            >
              {{ label }}
            </option>
          </select>
        </label>
      </template>
      <p
        v-if="!allowed || isHidden(list.error.value)"
        role="alert"
      >
        无权读取现场核对记录。
      </p>
      <p
        v-else-if="!online || list.isPaused.value"
        role="status"
      >
        网络已断开，恢复后可重新读取。
      </p>
      <p
        v-else-if="list.isFetching.value"
        role="status"
      >
        正在读取核对列表…
      </p>
      <p
        v-else-if="list.error.value"
        role="alert"
      >
        核对列表读取失败，请刷新列表。
      </p>
      <p
        v-else-if="listData && !listData.items.length"
        role="status"
      >
        当前范围没有核对记录。
      </p>
      <div
        v-else-if="listData"
        class="verification-table"
      >
        <table>
          <thead>
            <tr>
              <th scope="col">
                实物或位置
              </th>
              <th scope="col">
                位号
              </th>
              <th scope="col">
                现场时间
              </th>
              <th scope="col">
                核对结果
              </th>
              <th scope="col">
                办理状态
              </th>
            </tr>
          </thead>
          <tbody>
            <tr
              v-for="row in listData.items"
              :key="row.id"
            >
              <td>
                <el-button
                  text
                  @click="openDetail(row.id)"
                >
                  {{ row.equipCode || row.locationCode || "查看核对单" }}
                </el-button>
              </td>
              <td>{{ row.tagNo || "—" }}</td>
              <td>{{ formatDateTime(row.verifiedAt) }}</td>
              <td>{{ results[row.result] }}</td>
              <td>{{ displayStatus(row) }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </PageList>
    <section
      v-else
      class="panel verification-detail"
    >
      <header class="tool-toolbar">
        <h1 class="page-heading">
          现场核对详情
        </h1>
        <div>
          <el-button @click="leaveDetail">
            返回核对列表
          </el-button>
          <el-button
            v-if="live"
            :disabled="writing"
            :loading="detail.isFetching.value"
            @click="detail.refetch()"
          >
            刷新核对结果
          </el-button>
        </div>
      </header>
      <p
        v-if="!allowed || isHidden(detail.error.value)"
        role="alert"
      >
        核对单不存在或已不在可查看的范围内。
      </p>
      <p
        v-else-if="!online || detail.isPaused.value"
        role="status"
      >
        网络已断开，恢复后可重查原单。
      </p>
      <p
        v-else-if="writing || detail.isFetching.value"
        role="status"
      >
        正在核对当前结果…
      </p>
      <p
        v-else-if="detail.error.value"
        role="alert"
      >
        核对单读取失败，请刷新核对结果。
      </p>
      <template v-else-if="record">
        <h2>
          {{
            displayStatus({
              ...record,
              approvalResult: record.reviewId ? record.approvalResult : undefined,
            })
          }}
        </h2>
        <dl class="tool-summary">
          <div v-if="record.equipCode">
            <dt>实物编码</dt>
            <dd>{{ record.equipCode }}</dd>
          </div>
          <div v-if="record.locationCode">
            <dt>位置编码</dt>
            <dd>{{ record.locationCode }}</dd>
          </div>
          <div v-if="record.tagNo">
            <dt>现场位号</dt>
            <dd>{{ record.tagNo }}</dd>
          </div>
          <div v-if="record.target.equipmentVersion != null">
            <dt>现场核对时档案版本</dt>
            <dd>{{ record.target.equipmentVersion }}</dd>
          </div>
          <div v-if="record.installedAt">
            <dt>当时安装起点</dt>
            <dd>{{ formatDateTime(record.installedAt) }}</dd>
          </div>
          <div>
            <dt>现场结果</dt>
            <dd>{{ results[record.result] }}</dd>
          </div>
          <div>
            <dt>现场时间</dt>
            <dd>{{ formatDateTime(record.verifiedAt) }}</dd>
          </div>
          <div>
            <dt>接收时间</dt>
            <dd>{{ formatDateTime(record.receivedAt) }}</dd>
          </div>
          <div v-if="record.reviewedAt">
            <dt>复核时间</dt>
            <dd>{{ formatDateTime(record.reviewedAt) }}</dd>
          </div>
          <div v-if="record.reviewComment">
            <dt>复核意见</dt>
            <dd>{{ record.reviewComment }}</dd>
          </div>
        </dl>
        <p v-if="record.status === 'APPLIED' && record.appliedVersion != null">
          写回档案版本 {{ record.appliedVersion }}
        </p>
        <div
          v-if="record.original || record.proposed"
          class="verification-table"
        >
          <table>
            <thead>
              <tr>
                <th scope="col">
                  核对字段
                </th>
                <th scope="col">
                  原档
                </th>
                <th scope="col">
                  现场建议
                </th>
              </tr>
            </thead>
            <tbody>
              <tr
                v-for="field in differences"
                :key="field.key"
              >
                <th scope="row">
                  {{ field.label }}
                </th>
                <td>{{ field.before }}</td>
                <td>{{ field.after }}</td>
              </tr>
            </tbody>
          </table>
        </div>
        <p v-if="record.proposed?.useStatus != null || record.proposed?.techStatus != null">
          状态建议仅作为现场差异记录。
        </p>
        <VerificationPhotos
          :photos="record.photos"
          @recheck="recheckAfterPhotoDenial"
        />
        <p
          v-if="held"
          role="status"
        >
          该版本的办理结果待核实，请刷新核对结果。
        </p>
        <div
          v-else-if="options.length"
          class="tool-toolbar"
        >
          <el-button
            v-for="action in options"
            :key="action.code"
            :disabled="!!choice"
            @click="choose(action.code)"
          >
            {{ action.title }}
          </el-button>
        </div>
        <form
          v-if="choice"
          class="verification-confirm"
          @submit.prevent="submit"
        >
          <h3>{{ choice.title }}</h3>
          <p v-if="choice.code === 'apply'">
            请确认已核对原档、现场建议和证据。重要变更会转交设备组审批。
          </p>
          <p v-else-if="choice.code === 'withdraw'">
            撤回本人尚未办理的重要申请。核对原件仍保留，台账不变。
          </p>
          <p v-else-if="choice.code === 'complete'">
            请确认按设备组批准的原件办理写回。
          </p>
          <label
            v-if="choice.code !== 'complete' && choice.code !== 'withdraw'"
            class="verification-opinion"
          >
            {{ choice.requiresComment ? "复核意见（必填）" : "复核意见（选填）" }}
            <textarea
              v-model="comment"
              aria-label="复核意见"
              :required="choice.requiresComment"
              :maxlength="maxComment"
              rows="3"
            />
          </label>
          <div class="tool-toolbar">
            <el-button @click="clearIntent">
              取消办理
            </el-button>
            <el-button
              native-type="submit"
              type="primary"
              :disabled="!canSend"
              @click.prevent="submit"
            >
              提交办理
            </el-button>
          </div>
        </form>
      </template>
    </section>
  </section>
</template>

<style scoped>
nav {
  justify-content: flex-start;
}
select,
textarea {
  color: inherit;
  font: inherit;
  border: 1px solid var(--c-line);
  background: var(--c-surface);
}
select {
  margin-inline-start: 8px;
  padding: 5px 8px;
}
.verification-table {
  overflow: auto;
}
table {
  width: 100%;
  border-collapse: collapse;
  text-align: left;
}
td,
th {
  border-bottom: 1px solid var(--c-line);
  padding: 9px 12px;
  overflow-wrap: anywhere;
}
thead th {
  color: var(--c-text-2);
}
td .el-button {
  padding-inline: 0;
}
.verification-detail {
  display: grid;
  min-width: 0;
  grid-template-columns: minmax(0, 1fr);
  gap: 16px;
  padding: 16px;
}
h2,
p {
  margin: 0;
}
.verification-confirm {
  border-top: 1px solid var(--c-line);
  padding-top: 10px;
}
.verification-opinion {
  display: grid;
  gap: 6px;
  margin: 12px 0;
  max-width: 520px;
}
</style>
