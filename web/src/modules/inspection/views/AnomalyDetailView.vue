<script setup lang="ts">
import { computed, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import { useAuthStore } from "@/app/stores/auth";
import { inspection, type AnomalyAction, type InspectionSchema as Schema } from "@/api/inspection";
import { formatDateTime } from "@/utils/date-time";
import { levelLabel, unconfirmed } from "../execution-facts";
import { actionLabels, actionsFor, branchLabel, historyLabels, localInstant, pointLabel, sources, statusLabels } from "../anomaly";
import { useInspectionRead, useInspectionWrite, validVersion } from "../requests";
import PhotoEvidence from "../components/PhotoEvidence.vue";
import AnomalyPhotos from "../components/AnomalyPhotos.vue";

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();
const id = computed(() => String(route.params.id));
const resource = useInspectionRead(() => id.value, async (key, signal) => {
  const detail = await inspection.anomaly(key, signal);
  if (detail.anomaly?.id !== key) throw new Error("异常原件与所选单据不符，请重新读取。");
  return detail;
});
const detail = computed(() => resource.data.value);
const row = computed(() => detail.value?.anomaly);
const actions = computed(() => actionsFor(detail.value?.availableActions));
const selected = ref<AnomalyAction>();
const comment = ref("");
const until = ref("");
const photos = ref<Schema["AnomalyPhoto"][]>([]);
const uploading = ref(false);
const notice = ref("");
const write = useInspectionWrite();
function choose(action?: AnomalyAction) {
  selected.value = action;
  comment.value = until.value = "";
  photos.value = [];
}
function refresh() {
  choose();
  write.reset();
  resource.refresh();
}
function submit() {
  const action = selected.value;
  const version = row.value?.version;
  if (!action || !actions.value.includes(action) || !validVersion(version) || uploading.value) return;
  const body: Schema["AnomalyHandling"] = { version, comment: comment.value.trim() || undefined,
    observeUntil: localInstant(until.value), photos: photos.value };
  const original = id.value;
  void write.submit({ original, action, body }, (key, signal) =>
    inspection.handleAnomaly(original, action, body, key, signal), () => {
      notice.value = action === "to-repair" ? "已受理，请在报修分支核对实际单号和阶段。" : "已收到处置回执。";
      refresh();
    });
}
</script>

<template>
  <div class="inspection-stack">
    <div class="inspection-line">
      <RouterLink :to="{ name: 'inspection.anomaly.list', query: route.query }">
        返回异常台账
      </RouterLink>
      <button
        type="button"
        :disabled="write.busy.value || uploading"
        @click="refresh"
      >
        刷新原件
      </button>
    </div>
    <p
      v-if="notice"
      role="status"
    >
      {{ notice }}
    </p>
    <p
      v-if="resource.busy.value"
      role="status"
    >
      正在读取异常原件…
    </p>
    <p
      v-if="resource.failure.value"
      role="alert"
    >
      {{ resource.failure.value }}
    </p>
    <template v-if="row && detail">
      <section class="inspection-panel">
        <h1>{{ row.docNo }} · {{ pointLabel(row) }}</h1>
        <strong>{{ row.targetLabel || "对象名称未授权" }} · {{ levelLabel(row.level) }} · {{ statusLabels[row.status ?? ""] }}</strong>
        <dl class="inspection-facts">
          <div><dt>发现次数</dt><dd>{{ row.occurrenceCount }}</dd></div>
          <div><dt>首次发现</dt><dd>{{ formatDateTime(row.firstFoundAt) }}</dd></div>
          <div><dt>最近发现</dt><dd>{{ formatDateTime(row.lastFoundAt) }}</dd></div>
          <div><dt>处置期限</dt><dd>{{ formatDateTime(row.handleDeadline) }} {{ row.escalated ? "曾超时升级" : "" }}</dd></div>
          <div><dt>观察复查</dt><dd>{{ formatDateTime(row.observeUntil) }} {{ row.recheckDue ? "到期复查" : "" }}</dd></div>
        </dl>
        <p
          v-if="row.dualBranch"
          role="alert"
        >
          请同时电话通知。抢修与隐患各自跟踪，登记回执不能证明通知已送达。
        </p>
        <div class="inspection-line">
          <RouterLink
            v-if="detail.availableActions?.includes('to-hazard') && router.hasRoute('hazard.hazard.report')"
            :to="{ name: 'hazard.hazard.report', query: { source: id } }"
          >
            按本次发现转隐患
          </RouterLink>
          <button
            v-for="action in actions"
            :key="action"
            type="button"
            :disabled="write.busy.value || uploading || !!selected"
            @click="choose(action)"
          >
            {{ row.dualBranch && action === 'to-repair' ? "续办原事故抢修" : actionLabels[action] }}
          </button>
        </div>
        <form
          v-if="selected"
          @submit.prevent="submit"
        >
          <fieldset
            class="inspection-stack"
            :disabled="write.busy.value"
          >
            <legend>{{ actionLabels[selected] }}</legend>
            <p v-if="selected === 'to-repair'">
              核对原发现、现场材料和实物后确认报修。需要补充判断时保留草稿，提交后才关联。
            </p>
            <label v-if="selected === 'observe'">复查时间（厂区时间）
              <input
                v-model="until"
                required
                type="datetime-local"
              ></label>
            <label>{{ selected === "invalidate" ? "误报原因" : "处理说明" }}
              <textarea
                v-model="comment"
                :required="selected === 'invalidate' || selected === 'onsite-fixed'"
                rows="3"
              /></label>
            <AnomalyPhotos
              v-model="photos"
              v-model:uploading="uploading"
            />
            <p
              v-if="write.failure.value"
              role="alert"
            >
              {{ write.failure.value }}
            </p>
            <button
              v-if="write.conflict.value"
              type="button"
              @click="refresh"
            >
              版本或权限已变化，刷新原件
            </button>
            <div class="inspection-line">
              <button
                type="submit"
                :disabled="uploading || write.conflict.value || (selected === 'onsite-fixed' && !photos.length)"
              >
                确认{{ actionLabels[selected] }}{{ selected === "onsite-fixed" ? "（须附照片）" : "" }}
              </button>
              <button
                type="button"
                :disabled="uploading"
                @click="choose()"
              >
                取消
              </button>
            </div>
          </fieldset>
        </form>
      </section>
      <section class="inspection-panel">
        <h2>报修与隐患</h2>
        <p v-if="!detail.branches?.length">
          暂无可查看的关联分支。
        </p>
        <div
          v-for="branch in detail.branches"
          :key="branch.id"
        >
          <RouterLink
            v-if="branch.targetType === 'WO' && branch.targetId && router.hasRoute('maint.work-order.detail')"
            :to="{ name: 'maint.work-order.detail', params: { id: branch.targetId } }"
          >
            查看工单
          </RouterLink>
          <RouterLink
            v-if="branch.targetType === 'HAZARD' && branch.targetId && router.hasRoute('hazard.hazard.detail')"
            :to="{ name: 'hazard.hazard.detail', params: { id: branch.targetId } }"
          >
            查看隐患
          </RouterLink>
          {{ branchLabel(branch) }} · {{ formatDateTime(branch.stateAt ?? branch.linkedAt ?? branch.requestedAt) }}
        </div>
      </section>
      <section class="inspection-panel">
        <h2>历次发现</h2>
        <article
          v-for="(item, index) in detail.occurrences"
          :key="item.id"
          class="inspection-stack"
        >
          <strong>第 {{ index + 1 }} 次 · {{ sources[item.source ?? ""] }} · {{ levelLabel(item.level) }}</strong>
          <div class="inspection-line">
            <span>发生 {{ formatDateTime(item.foundAt) }}</span><span>接收 {{ formatDateTime(item.receivedAt) }}</span>
            <span v-if="item.timeSuspect">终端时间存疑</span>
            <span v-if="item.originalLevel">原判 {{ levelLabel(item.originalLevel) }}</span>
            <span v-if="item.value != null">记录值 {{ item.value }} {{ item.unitCode }}</span>
            <span v-if="item.itemVersion != null">检查项版本 {{ item.itemVersion }}</span>
          </div>
          <span v-if="item.description || item.phenomenonCode">{{ item.phenomenonCode }} {{ item.description }}</span>
          <span v-if="item.trend">{{ item.trend.reason === "RISE" ? "连续上升 " + item.trend.riseCount + " 次" :
            "变化率超过 " + item.trend.ratePct + "%" }} · 依据 {{ item.trend.recordIds?.length }} 笔测量</span>
          <span v-if="item.photoMissing">原件缺少策略要求的照片</span>
          <PhotoEvidence
            v-if="item.photoIds?.length"
            :file-ids="item.photoIds"
          />
          <RouterLink
            v-if="item.recordId && auth.can('inspection:record:view') && router.hasRoute('inspection.record.detail')"
            :to="{ name: 'inspection.record.detail', params: { recordId: item.recordId } }"
          >
            查看巡检原记录
          </RouterLink>
        </article>
      </section>
      <section class="inspection-panel">
        <h2>处置历史</h2>
        <article
          v-for="h in detail.history"
          :key="h.version"
        >
          <strong>{{ historyLabels[h.action ?? ""] ?? unconfirmed }} · {{ statusLabels[h.toStatus ?? ""] }}</strong>
          <p>
            {{ formatDateTime(h.actedAt) }} · 接收 {{ formatDateTime(h.receivedAt) }}
            {{ h.timeSuspect ? "终端时间存疑" : "" }} {{ h.comment }}
          </p>
          <p v-if="h.observeUntil">
            复查期限 {{ formatDateTime(h.observeUntil) }}
          </p>
          <PhotoEvidence
            v-if="h.photoIds?.length"
            :file-ids="h.photoIds"
          />
        </article>
      </section>
    </template>
  </div>
</template>
