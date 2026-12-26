<script setup lang="ts">
import { useQueryClient } from "@tanstack/vue-query";
import { ref, watch } from "vue";
import { getEquipment, listAssets } from "@/api/asset";
import { client, unwrap } from "@/api/client";
import type { components } from "@/api/generated/schema";
import { errorMessage } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";
import { changeStates, describeCode } from "../presentation";

type Model = components["schemas"];
const props = defineProps<{ equipment?: Model["EquipmentArchiveRef"]; changeId?: string }>();
const auth = useAuthStore();
const cache = useQueryClient();
const show = ref(false), busy = ref(false), reviewed = ref(false);
const keyword = ref(""), reason = ref(""), time = ref(""), note = ref("");
const choices = ref<Model["EquipmentLedgerRef"][]>([]);
const spare = ref<Model["EquipmentArchiveRef"]>();
const pair = ref<Model["ReplacementView"]>();
let generation = 0;
async function run<T>(task: () => Promise<T>, accept: (value: T) => void) {
  if (busy.value) return;
  const at = generation;
  busy.value = true;
  note.value = "";
  try {
    const value = await task();
    if (at === generation) accept(value);
  } catch (err) {
    if (at === generation) note.value = errorMessage(err);
  } finally {
    if (at === generation) busy.value = false;
  }
}
function read(id: string) {
  return client.GET("/api/v1/asset/replacements/{id}", { params: { path: { id } } }).then(unwrap);
}
watch([() => auth.user, () => props.changeId, () => props.equipment], (_, __, reset) => {
  reset(() => { generation++; });
  busy.value = reviewed.value = show.value = false;
  choices.value = [];
  spare.value = pair.value = undefined;
  keyword.value = reason.value = time.value = note.value = "";
  const id = props.changeId;
  if (id) void run(() => read(id), value => { pair.value = value; });
}, { immediate: true });
function search() {
  spare.value = undefined;
  choices.value = [];
  void run(() => listAssets("equipment", 1, { q: keyword.value.trim() }), result => {
    if (result.kind === "equipment") choices.value = result.items ?? [];
    if (!choices.value.length) note.value = "未找到匹配的设备";
  });
}
function choose(id?: string) {
  if (id) void run(() => getEquipment(id), row => { if (row.id === id) spare.value = row; });
}
function apply() {
  const old = props.equipment, next = spare.value;
  if (!old?.id || !next?.id || !old.locationId || old.version === undefined || next.version === undefined || !reason.value.trim()) return;
  const body = { originalId: old.id, replacementId: next.id, locationId: old.locationId,
    originalVersion: old.version, replacementVersion: next.version, reason: reason.value.trim() };
  void run(() => client.POST("/api/v1/asset/replacements", { body }).then(unwrap), value => {
    pair.value = value;
    show.value = false;
    void cache.invalidateQueries({ queryKey: ["asset", "change"] });
  });
}
function execute() {
  const row = pair.value;
  if (!row?.removeId || !row.availableActions?.includes("execute") || !reviewed.value ||
      row.removeVersion === undefined || row.installVersion === undefined || !time.value) return;
  const id = row.removeId;
  const body = { removeVersion: row.removeVersion, installVersion: row.installVersion,
    executedAt: time.value.replace(/T..:..$/, "$&:00") + "+08:00" };
  void run(async () => {
    await client.POST("/api/v1/asset/replacements/{id}/actions/execute", { params: { path: { id } }, body }).then(unwrap);
    const saved = await read(id);
    if (!saved.completed || saved.removeId !== id || saved.installId !== row.installId ||
      Date.parse(saved.executedAt ?? "") !== Date.parse(body.executedAt)) throw new Error("换装结果未核对，请刷新两项申请");
    return saved;
  }, saved => {
    pair.value = saved;
    void cache.invalidateQueries({ queryKey: ["asset"] });
  });
}
</script>

<template>
  <section
    class="swap"
    aria-label="关联换装"
  >
    <button
      v-if="equipment && !pair"
      type="button"
      data-replacement
      @click="show = !show"
    >
      {{ show ? "收起换装" : "申请换装" }}
    </button>
    <fieldset
      v-if="show && equipment"
      :disabled="busy"
    >
      <legend>换下 {{ equipment.equipCode }} · {{ equipment.tagNo }}，保留原归属</legend>
      <label>替换件编号或名称 <input
        v-model="keyword"
        type="search"
        @input="spare = undefined; choices = []"
      ></label>
      <button
        :disabled="!keyword.trim()"
        type="button"
        @click="search"
      >
        查找替换件
      </button>
      <button
        v-for="row in choices"
        :key="row.id"
        type="button"
        @click="choose(row.id)"
      >
        {{ row.equipCode }} · {{ row.name }} · {{ row.tagNo || "无当前位号" }}
      </button>
      <template v-if="spare">
        <p>拟装入 {{ spare.equipCode }} · {{ spare.name }}，两项均批准后一起执行。</p>
        <label>换装原因 <textarea
          v-model="reason"
          maxlength="500"
        /></label>
        <button
          type="button"
          :disabled="!reason.trim()"
          @click="apply"
        >
          确认建立两项申请
        </button>
      </template>
    </fieldset>
    <template v-if="pair">
      <h3>{{ pair.completed ? "换装已执行" : "关联换装 · 请分别提交两项申请" }}</h3>
      <router-link :to="'/asset/changes/' + pair.removeId">
        拆下 {{ pair.originalCode }} · {{ pair.removeNo }} · {{ describeCode(changeStates, pair.removeStatus) }}
      </router-link>
      <router-link :to="'/asset/changes/' + pair.installId">
        装入 {{ pair.replacementCode }} · {{ pair.installNo }} · {{ describeCode(changeStates, pair.installStatus) }}
      </router-link>
      <fieldset
        v-if="pair.availableActions?.includes('execute')"
        :disabled="busy"
      >
        <label>实际换装时间（北京时间） <input
          v-model="time"
          type="datetime-local"
          step="1"
          @input="reviewed = false"
        ></label>
        <label><input
          v-model="reviewed"
          type="checkbox"
        >已核实两台实物同刻交接，原设备保留原归属</label>
        <button
          type="button"
          :disabled="!time || !reviewed"
          @click="execute"
        >
          一起执行拆装
        </button>
      </fieldset>
    </template>
    <p
      v-if="note"
      role="alert"
    >
      {{ note }}
    </p>
  </section>
</template>

<style scoped>
.swap, fieldset { display: grid; gap: 8px; justify-items: start; min-width: 0; }
fieldset { border: 1px solid currentColor; padding: 12px; }
label { display: flex; gap: 6px; flex-wrap: wrap; }
</style>
