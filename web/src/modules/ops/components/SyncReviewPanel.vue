<script setup lang="ts">
import { onBeforeUnmount, onMounted, ref } from "vue";
import { client, requireOk, unwrap } from "@/api/client";
import type { components } from "@/api/generated/schema";

type Row = components["schemas"]["SyncReviewView"];
type Finding = NonNullable<components["schemas"]["SyncReviewInput"]["decision"]>;
const labels = { APPLIED: "已查证生效", REJECTED: "已查证明确拒绝", RETRY: "已查证未生效且无不可逆影响，允许原号重试" };
const items = ref<{ row: Row; action: "propose" | "confirm"; decision?: Finding; evidence: string }[]>([]);
const evidenceMaxLength = 500; // syn_op_review.evidence 列宽
const busy = ref(false);
const message = ref("");
const abort = new AbortController();

async function load(note = "") {
  if (abort.signal.aborted) return;
  busy.value = true;
  items.value = [];
  message.value = note;
  try {
    const rows = await unwrap(await client.GET("/api/v1/sync/reviews", { cache: "no-store", signal: abort.signal }));
    for (const row of rows) {
      const action = row.availableActions?.find((a): a is "propose" | "confirm" => a === "propose" || a === "confirm");
      if (!action || !row.id || row.version == null) continue;
      const decision = action === "confirm" ? (Object.keys(labels) as Finding[]).find((key) => key === row.proposed) : undefined;
      if (action === "confirm" && !decision) continue;
      items.value.push({ row, action, decision, evidence: "" });
    }
  } catch {
    message.value = "无法读取待核操作，请刷新后再核对。";
  } finally {
    busy.value = false;
  }
}

async function act(item: (typeof items.value)[number]) {
  const { id, version } = item.row;
  const evidence = item.evidence.trim();
  if (busy.value || !id || version == null || !item.decision || !evidence || evidence.length > evidenceMaxLength) return;
  busy.value = true;
  const options = { params: { path: { id } }, body: { version, decision: item.decision, evidence }, signal: abort.signal };
  try {
    await requireOk(item.action === "propose"
      ? await client.POST("/api/v1/sync/reviews/{id}/actions/propose", options)
      : await client.POST("/api/v1/sync/reviews/{id}/actions/confirm", options));
    await load("意见已提交。");
  } catch {
    await load("提交结果未确认，请先回查办理记录。");
  }
}
onMounted(() => load());
onBeforeUnmount(() => abort.abort());
</script>

<template>
  <section aria-label="同步待核">
    <p>请按原业务记录独立核实。证据不足时保留待核，不提交结论。</p>
    <button
      type="button"
      :disabled="busy"
      @click="load()"
    >
      刷新待核记录
    </button>
    <p role="status">
      {{ message || (busy ? "正在读取" : items.length ? "每次显示最早的 100 项以内" : "暂无可办理记录") }}
    </p>
    <form
      v-for="item in items"
      :key="item.row.id"
      @submit.prevent="act(item)"
    >
      <p>{{ item.row.operation }} · 操作号 {{ item.row.opId }} · 对象 {{ item.row.entityId }} · 接收于 {{ item.row.receivedAt }}</p>
      <label v-if="item.action === 'propose'">核对结果
        <select
          v-model="item.decision"
          required
        >
          <option
            disabled
            :value="undefined"
          >请按证据选择</option>
          <option
            v-for="(name, code) in labels"
            :key="code"
            :value="code"
          >{{ name }}</option>
        </select>
      </label>
      <p v-else-if="item.decision">
        待复核意见 {{ labels[item.decision] }} · {{ item.row.evidence }}
      </p>
      <label>证据引用与原因 <textarea
        v-model="item.evidence"
        required
        :maxlength="evidenceMaxLength"
      /></label>
      <button :disabled="busy || !item.decision || !item.evidence.trim()">
        {{ item.action === "propose" ? "提交核对意见" : "复核并确认该结论" }}
      </button>
    </form>
  </section>
</template>

<style scoped>
form { border-block-start: 1px solid var(--el-border-color); padding-block: 12px; overflow-wrap: anywhere; }
label { display: block; margin-block: 8px; }
textarea, select { max-width: 100%; vertical-align: middle; }
</style>
