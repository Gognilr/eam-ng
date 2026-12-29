<script setup lang="ts">
import { computed, ref } from "vue";
import { inspection, type InspectionSchema as S } from "@/api/inspection";
import ReferencePicker from "./ReferencePicker.vue";
import { frequencies, layers, targetKinds } from "../labels";
import { named, type Choice } from "../references";
import { useInspectionRead, validVersion } from "../requests";
import type { Pending } from "../plan-input";

const props = defineProps<{ original?: S["PlanView"]; riskDraft?: boolean }>();
const emit = defineEmits<{ save: [S["PlanDefinition"], Pending | undefined] }>();
const original = props.original?.definition;
const code = ref(original?.code ?? "");
const name = ref(original?.name ?? "");
const targetKind = ref<S["PlanDefinition"]["targetKind"]>(original?.targetKind ?? "ROUTE");
const target = ref<Choice | undefined>(
  original
    ? {
        id: original.targetId,
        label: props.original?.targetName ?? "原目标",
        selectable: true,
        version: original.targetVersion,
        layer: original.layer,
        ownerOrgId: original.ownerOrgId,
        unitId: original.unitId,
      }
    : undefined,
);
const owner = ref(named(original?.ownerOrgId));
const unit = ref(named(original?.unitId));
const assignment = ref(original?.execPostId ? "post" : "team");
const team = ref(named(original?.execOrgId));
const postOrg = ref(named(original?.execPostOrgId));
const post = ref(named(original?.execPostId));
const layer = ref<S["CheckDefinition"]["layer"]>(original?.layer ?? "PATROL");
const kind = ref<S["Frequency"]["kind"]>(original?.frequency.kind ?? "EVERY_N_HOURS");
const anchor = ref(original?.frequency.anchor ?? "");
const hours = ref(original?.frequency.hours);
const times = ref([...(original?.frequency.times ?? [])]);
const offsets = ref<Array<number | undefined>>([
  ...(original?.frequency.shiftOffsetsMinutes ?? []),
]);
const weekday = ref(original?.frequency.dayOfWeek);
const monthDay = ref(original?.frequency.dayOfMonth);
const event = ref(original?.frequency.event);
const windowMinutes = ref(original?.windowMinutes);
const from = ref(original?.validFrom ?? "");
const to = ref(original?.validTo ?? "");
const switchPoint = ref<Choice | undefined>(original?.switchCheckpointId
  ? { id: original.switchCheckpointId, version: original.switchCheckpointVersion, selectable: true, label: "原计划点位" }
  : undefined);
const nfc = ref(original?.nfcRequired ?? true);
const enabled = ref(original?.enabled ?? true);
const pending = ref<Pending>();
const validation = ref("");
const weekdays = ["周一", "周二", "周三", "周四", "周五", "周六", "周日"];
const anchored = computed(() =>
  ["EVERY_N_HOURS", "DAILY", "WEEKLY", "MONTHLY"].includes(kind.value),
);
const pickerKind = computed(() =>
  targetKind.value === "ROUTE"
    ? "plan-route"
    : targetKind.value === "OBJ_GROUP"
      ? "plan-group"
      : "switch",
);
const shifts = useInspectionRead(
  () => (kind.value === "PER_SHIFT" ? owner.value?.id : undefined),
  inspection.shifts,
);
const orgs = useInspectionRead(
  () => (owner.value || postOrg.value || team.value ? true : undefined),
  (_, signal) => inspection.orgs(signal),
  false,
);
const units = useInspectionRead(() => unit.value?.id, inspection.location, false);
const selectedUnit = computed(() =>
  unit.value && units.data.value?.name
    ? { ...unit.value, label: units.data.value.name }
    : unit.value,
);
const posts = useInspectionRead(
  () => (original?.execPostOrgId === postOrg.value?.id ? original?.execPostOrgId : undefined),
  inspection.posts,
  false,
);

function orgChoice(choice?: Choice) {
  const match = orgs.data.value?.find((row) => row.id === choice?.id);
  return choice && match?.name ? { ...choice, label: match.name } : choice;
}

function postChoice(choice?: Choice) {
  const match = posts.data.value?.find((row) => row.id === choice?.id);
  return choice && match?.name ? { ...choice, label: match.name } : choice;
}

function changeTargetKind() {
  switchPoint.value = undefined;
  target.value = undefined;
  owner.value = undefined;
  unit.value = undefined;
}

function selectTarget(choice: Choice) {
  switchPoint.value = undefined;
  if (targetKind.value === "SWITCH") {
    if (unit.value?.id !== choice.unitId) unit.value = undefined;
  } else if (owner.value?.id !== choice.ownerOrgId) {
    owner.value = named(choice.ownerOrgId);
    unit.value = undefined;
  }
  target.value = choice;
}

function selectUnit(choice: Choice) {
  unit.value = choice;
  if (targetKind.value === "SWITCH") owner.value = named(choice.ownerOrgId);
}

function frequency(): S["Frequency"] {
  switch (kind.value) {
    case "EVERY_N_HOURS":
      return { kind: kind.value, anchor: anchor.value, hours: hours.value };
    case "DAILY":
      return { kind: kind.value, anchor: anchor.value };
    case "WEEKLY":
      return { kind: kind.value, anchor: anchor.value, dayOfWeek: weekday.value };
    case "MONTHLY":
      return { kind: kind.value, anchor: anchor.value, dayOfMonth: monthDay.value };
    case "TIMES_OF_DAY":
      return { kind: kind.value, times: [...times.value] };
    case "PER_SHIFT":
      return {
        kind: kind.value,
        shiftOffsetsMinutes: offsets.value.filter(
          (value): value is number => typeof value === "number",
        ),
      };
    case "EVENT":
      return { kind: kind.value, event: event.value };
  }
}

function submit() {
  const current = target.value;
  const ownerId = owner.value?.id;
  const window = windowMinutes.value;
  validation.value = "";
  const invalid = (message: string) => {
    validation.value = message;
  };
  if (
    !code.value ||
    !name.value ||
    !current ||
    !validVersion(current.version) ||
    !ownerId ||
    !window
  ) {
    return invalid("请填写计划名称、编码、时间窗，并选择有版本的排程对象和属地。");
  }
  if (unit.value?.ownerOrgId && unit.value.ownerOrgId !== ownerId)
    return invalid("装置须属于计划的属地。");
  if (
    targetKind.value === "SWITCH" &&
    (!current.unitId || unit.value?.id !== current.unitId || (nfc.value && !switchPoint.value))
  ) {
    return invalid("请选择主备组所属装置。强制 NFC 时须选择同组位号上已绑标签的打卡点。");
  }
  if (assignment.value === "team" ? !team.value : !post.value || !postOrg.value)
    return invalid("请选择执行班组或岗位。");
  if (!from.value || (to.value && to.value < from.value)) return invalid("请核对生效日期范围。");
  const rule = frequency();
  if (rule.kind === "EVENT" && (!rule.event || !unit.value))
    return invalid("请选择装置和触发事件。");
  if (
    rule.kind === "TIMES_OF_DAY" &&
    (!times.value.length || new Set(times.value).size !== times.value.length)
  ) {
    return invalid("至少添加一个时刻，各时刻不能重复。");
  }
  if (
    rule.kind === "PER_SHIFT" &&
    (!shifts.data.value?.starts?.length ||
      !rule.shiftOffsetsMinutes?.length ||
      rule.shiftOffsetsMinutes.length !== offsets.value.length ||
      new Set(rule.shiftOffsetsMinutes).size !== rule.shiftOffsetsMinutes.length)
  ) {
    return invalid("须读取生效班首，并填写各次互不重复的班内偏移。");
  }
  emit(
    "save",
    {
      code: code.value,
      name: name.value,
      targetKind: targetKind.value,
      targetId: current.id,
      targetVersion: current.version,
      layer: targetKind.value === "SWITCH" ? layer.value : (current.layer ?? layer.value),
      ownerOrgId: ownerId,
      unitId: unit.value?.id,
      execOrgId: assignment.value === "team" ? team.value?.id : undefined,
      execPostId: assignment.value === "post" ? post.value?.id : undefined,
      execPostOrgId: assignment.value === "post" ? postOrg.value?.id : undefined,
      frequency: rule,
      windowMinutes: window,
      validFrom: from.value,
      validTo: to.value || undefined,
      switchCheckpointId: switchPoint.value?.id,
      switchCheckpointVersion: switchPoint.value?.version,
      nfcRequired: nfc.value,
      enabled: enabled.value,
    },
    pending.value,
  );
}
</script>

<template>
  <form
    class="inspection-stack"
    @submit.prevent="submit"
  >
    <fieldset class="inspection-stack">
      <legend>计划与排程对象</legend>
      <div class="inspection-grid">
        <label
          >计划编码<input
            v-model.trim="code"
            required
            maxlength="40"
        /></label>
        <label
          >计划名称<input
            v-model.trim="name"
            required
            maxlength="100"
        /></label>
        <label
          >对象类型
          <select
            v-model="targetKind"
            @change="changeTargetKind"
          >
            <option
              v-for="(title, value) in targetKinds"
              :disabled="props.riskDraft && value === 'SWITCH'"
              :key="value"
              :value="value"
            >
              {{ title }}
            </option>
          </select>
        </label>
      </div>
      <ReferencePicker
        :kind="pickerKind"
        :caption="targetKinds[targetKind]"
        :selected="target"
        @select="selectTarget"
      />
      <p v-if="target">
        目标版本 {{ target.version ?? "—"
        }}<span v-if="target.layer && targetKind !== 'SWITCH'"> · {{ layers[target.layer] }}</span>
      </p>
      <label v-if="targetKind === 'SWITCH'"
        >巡检层次
        <select v-model="layer">
          <option
            v-for="(title, value) in layers"
            :key="value"
            :value="value"
          >
            {{ title }}
          </option>
        </select>
      </label>
      <p v-if="owner">属地 · {{ orgChoice(owner)?.label }}</p>
      <ReferencePicker
        kind="unit"
        caption="装置"
        :selected="selectedUnit"
        clearable
        @select="selectUnit"
        @clear="unit = undefined"
      />
      <ReferencePicker v-if="targetKind === 'SWITCH'" kind="checkpoint" caption="主备组打卡点"
        clearable :selected="switchPoint" @select="switchPoint = $event" @clear="switchPoint = undefined" />
    </fieldset>
    <fieldset class="inspection-stack">
      <legend>执行分派</legend>
      <div class="inspection-line">
        <label
          ><input
            v-model="assignment"
            type="radio"
            value="team"
          />班组</label
        >
        <label
          ><input
            v-model="assignment"
            type="radio"
            value="post"
          />岗位</label
        >
      </div>
      <ReferencePicker
        v-if="assignment === 'team'"
        kind="team"
        caption="执行班组"
        :selected="orgChoice(team)"
        @select="team = $event"
      />
      <template v-else>
        <ReferencePicker
          kind="org"
          caption="岗位所属单位"
          :selected="orgChoice(postOrg)"
          @select="
            postOrg = $event;
            post = undefined;
          "
        />
        <ReferencePicker
          v-if="postOrg"
          kind="post"
          caption="执行岗位"
          :parent-id="postOrg.id"
          :selected="postChoice(post)"
          @select="post = $event"
        />
      </template>
    </fieldset>
    <fieldset class="inspection-stack">
      <legend>频次、窗口与有效期（工厂时间）</legend>
      <div class="inspection-grid">
        <label
          >频次
          <select v-model="kind">
            <option
              v-for="(title, value) in frequencies"
              :key="value"
              :value="value"
            >
              {{ title }}
            </option>
          </select>
        </label>
        <label v-if="anchored"
          >起点时刻<input
            v-model="anchor"
            type="time"
            required
        /></label>
        <label v-if="kind === 'EVERY_N_HOURS'"
          >间隔小时<input
            v-model.number="hours"
            type="number"
            min="1"
            step="1"
            required
        /></label>
        <label v-if="kind === 'WEEKLY'"
          >执行日
          <select
            v-model="weekday"
            required
          >
            <option :value="undefined">请选择</option>
            <option
              v-for="(title, index) in weekdays"
              :key="title"
              :value="index + 1"
            >
              {{ title }}
            </option>
          </select>
        </label>
        <label v-if="kind === 'MONTHLY'"
          >执行日（短月按月末）<input
            v-model.number="monthDay"
            type="number"
            min="1"
            max="31"
            step="1"
            required
        /></label>
        <label v-if="kind === 'EVENT'"
          >触发事件
          <select
            v-model="event"
            required
          >
            <option :value="undefined">请选择</option>
            <option value="AFTER_START">装置开车后</option>
            <option value="BEFORE_STOP">装置停车前</option>
          </select>
        </label>
        <label
          >时间窗（分钟）<input
            v-model.number="windowMinutes"
            type="number"
            min="1"
            step="1"
            required
        /></label>
        <label
          >生效日期<input
            v-model="from"
            type="date"
            required
        /></label>
        <label
          >截止日期<input
            v-model="to"
            type="date"
            :min="from || undefined"
        /></label>
      </div>
      <p
        v-if="kind === 'EVENT'"
        role="status"
      >
        装置开停车登记窗口当前缺少已接入的来源。启用时由服务器核对来源。
      </p>
      <template v-if="kind === 'TIMES_OF_DAY'">
        <div
          v-for="(_, index) in times"
          :key="index"
          class="inspection-line"
        >
          <label
            >执行时刻 {{ index + 1 }}
            <input
              v-model="times[index]"
              type="time"
              required
          /></label>
          <button
            type="button"
            @click="times.splice(index, 1)"
          >
            移除时刻
          </button>
        </div>
        <button
          type="button"
          @click="times.push('')"
        >
          添加时刻
        </button>
      </template>
      <template v-if="kind === 'PER_SHIFT'">
        <p v-if="!owner">请先选择具有属地的对象。</p>
        <p
          v-else-if="shifts.busy.value"
          role="status"
        >
          正在读取生效班首…
        </p>
        <p
          v-else-if="shifts.failure.value"
          role="alert"
        >
          {{ shifts.failure.value }}
          <button
            type="button"
            @click="shifts.refresh"
          >
            重新读取
          </button>
        </p>
        <p v-else>生效班首 · {{ shifts.data.value?.starts?.join("、") || "缺少配置" }}</p>
        <div
          v-for="(_, index) in offsets"
          :key="index"
          class="inspection-line"
        >
          <label
            >第 {{ index + 1 }} 次距班首（分钟）
            <input
              v-model.number="offsets[index]"
              type="number"
              min="0"
              step="1"
              required
          /></label>
          <button
            type="button"
            @click="offsets.splice(index, 1)"
          >
            移除此项
          </button>
        </div>
        <button
          type="button"
          @click="offsets.push(undefined)"
        >
          添加班内排程时刻
        </button>
      </template>
      <div class="inspection-line">
        <label
          ><input
            v-model="nfc"
            type="checkbox"
          />要求 NFC 打卡</label
        >
        <label
          ><input
            v-model="enabled"
            :disabled="props.riskDraft"
            type="checkbox"
          />启用计划</label
        >
      </div>
    </fieldset>
    <fieldset
      v-if="original && !props.riskDraft"
      class="inspection-stack"
    >
      <legend>已生成任务的影响</legend>
      <p v-if="props.original?.pendingCount !== undefined">
        当前可处理的未开始任务 · {{ props.original.pendingCount }} 项（以提交时回执为准）
      </p>
      <label
        ><input
          v-model="pending"
          type="radio"
          value="KEEP"
          required
        />保留未开始任务，新排程从保留窗口之后接续</label
      >
      <label
        ><input
          v-model="pending"
          type="radio"
          value="REGENERATE"
          required
        />撤回未开始任务并按新计划重排</label
      >
      <p>执行中和已结束任务保留原计划版本。</p>
    </fieldset>
    <p
      v-if="validation"
      role="alert"
    >
      {{ validation }}
    </p>
    <button
      type="submit"
      class="inspection-primary"
    >
      {{ props.riskDraft ? "采用此排程，继续选择检查项" : "保存计划" }}
    </button>
  </form>
</template>
