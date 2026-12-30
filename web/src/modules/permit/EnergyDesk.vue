<script setup lang="ts">
import { ref, watch, computed } from "vue";
import { useRoute } from "vue-router";
import { errorMessage } from "@/api/problem";
import { get, post, operation, stamp, label, localTime, type Model } from "./permit";
import { useAuthStore } from "@/app/stores/auth";
import "./permit.css";
const auth = useAuthStore();

const route = useRoute(), key = operation();
const root = "specialty/energy";
const plan = ref<Model["EnergyPlan"]>({ kind: "POWER" });
const items = ref<Model["EnergyView"][]>([]), selected = ref<Model["EnergyView"]>();
const file = computed(() => selected.value?.file);
const pending = ref(false), editing = ref(false), error = ref(""), lines = ref(""), due = ref("");
const ids = ["POWER", "INTERLOCK", "WORK", "SWITCH", "TEMP", "VALVE"];
let epoch = 0;
async function refresh(id?: string) {
  const mark = ++epoch;
  selected.value = undefined; items.value = []; error.value = ""; editing.value = false;
  try {
    const rows = await get<Model["EnergyView"][]>(root);
    const current = id ? await get<Model["EnergyView"]>(root + "/" + encodeURIComponent(id)) : undefined;
    if (mark === epoch) { items.value = rows; selected.value = current; }
  } catch (e) { if (mark === epoch) error.value = errorMessage(e); }
}
watch(() => route.fullPath, () => {
  plan.value = { kind: "POWER", order: String(route.query.order ?? "") };
  void refresh(String(route.params.id ?? ""));
}, { immediate: true });
async function save() {
  if (pending.value) return;
  const mark = epoch;
  pending.value = true;
  try {
    const data = { ...plan.value, due: localTime(due.value), steps: lines.value.split("\n").map(x => x.trim()).filter(Boolean),
      origin: plan.value.kind === "INTERLOCK" ? plan.value.origin : undefined };
    const receipt = await post<Model["EnergyView"]>(root, { operation: key(data), plan: data });
    if (mark === epoch) await refresh(receipt.file?.id);
  } catch (e) { if (mark === epoch) error.value = errorMessage(e); }
  finally { pending.value = false; }
}
</script>

<template>
  <main class="permit-desk">
    <header>
      <h1>专业联系单</h1><button @click="refresh(file?.id)">
        刷新
      </button>
      <button
        v-if="auth.can('specialty:energy:apply')"
        class="primary"
        @click="editing = !editing"
      >
        {{ editing ? "返回" : "编制联系单" }}
      </button>
      <RouterLink :to="{path:'/maint/permits',query:{order:plan.order}}">
        查综合票
      </RouterLink>
    </header>
    <p
      v-if="error"
      role="alert"
      class="warn"
    >
      {{ error }}
    </p>
    <form
      v-if="editing"
      @submit.prevent="save"
    >
      <fieldset class="fields">
        <legend>专业范围</legend>
        <label>类别<select v-model="plan.kind"><option
          v-for="id in ids"
          :key="id"
          :value="id"
        >{{ label(id) }}</option></select></label>
        <label>工单标识<input
          v-model.trim="plan.order"
          required
        ></label>
        <label>隔离点<input
          v-model.trim="plan.point"
          required
        ></label>
        <label>回路 / 管线<input
          v-model.trim="plan.circuit"
          required
        ></label>
        <label>开关 / 阀位 / 接入点<input
          v-model.trim="plan.selector"
          required
        ></label>
        <label>影响范围<input
          v-model.trim="plan.impact"
          required
        ></label>
        <label>电压等级 / 联锁等级 / 工作票类别<input
          v-model.trim="plan.grade"
          required
        ></label>
        <label v-if="plan.kind==='INTERLOCK'">联锁台账原件标识<input
          v-model.trim="plan.origin"
          required
        ></label>
        <label>计划恢复时间（北京时间）<input
          v-model="due"
          type="datetime-local"
          required
        ></label>
        <label>依据及操作要求<textarea
          v-model.trim="plan.instruction"
          required
        /></label>
        <label>逐项措施或倒闸步骤（一行一项）<textarea
          v-model="lines"
          rows="5"
          :required="['WORK','SWITCH'].includes(plan.kind ?? '')"
        /></label>
      </fieldset>
      <nav>
        <button
          class="primary"
          :disabled="pending"
        >
          保存待申请单
        </button>签批及执行须在受控终端办理，系统不下发设备指令。
      </nav>
    </form>
    <template v-else>
      <section
        v-if="file"
        class="sheet"
      >
        <h2>{{ label(file.plan?.kind) }} · {{ file.number }} · {{ label(file.status) }}</h2>
        <p>{{ file.plan?.point }}　{{ file.plan?.circuit }}　{{ file.plan?.selector }}　{{ file.plan?.grade }}　{{ file.plan?.impact }}</p>
        <p>{{ file.plan?.instruction }}　应恢复 {{ stamp(file.plan?.due) }}</p>
        <ol>
          <li
            v-for="step in file.plan?.steps"
            :key="step"
          >
            {{ step }}
          </li>
        </ol>
        <p>应办顺序　{{ file.sequence?.map(label).join(" → ") }}</p>
        <table class="data">
          <thead><tr><th>实绩</th><th>时间</th><th>结论与锁牌</th><th>签认回执</th></tr></thead>
          <tbody>
            <tr
              v-for="r in file.log"
              :key="r.signature"
            >
              <td>{{ label(r.action) }}</td><td>{{ stamp(r.time) }}</td>
              <td>{{ label(r.result?.outcome) }}　{{ r.result?.note }}　{{ r.result?.lockNo }} {{ r.result?.tagNo }}</td><td>{{ r.signature }}</td>
            </tr>
          </tbody>
        </table>
      </section>
      <div class="scroll">
        <table class="data">
          <thead><tr><th>单号</th><th>类型</th><th>回路及点位</th><th>当前状态</th><th>计划恢复</th></tr></thead>
          <tbody>
            <tr
              v-for="{file:f} in items"
              :key="f?.id"
            >
              <td>
                <button @click="refresh(f?.id)">
                  {{ f?.number }}
                </button>
              </td>
              <td>{{ label(f?.plan?.kind) }}</td><td>{{ f?.plan?.circuit }} / {{ f?.plan?.point }}</td>
              <td>{{ label(f?.status) }}</td><td>{{ stamp(f?.plan?.due) }}</td>
            </tr>
          </tbody>
        </table>
      </div>
    </template>
  </main>
</template>
