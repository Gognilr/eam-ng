<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { inspection, type InspectionSchema as S } from "@/api/inspection";
import { formatDateTime } from "@/utils/date-time";
import EquipmentMembers from "../components/EquipmentMembers.vue";
import ReferencePicker from "../components/ReferencePicker.vue";
import { layers } from "../labels";
import { equipmentLabel, label, named, type Choice } from "../references";
import { actionsInclude, useInspectionRead, useInspectionWrite, validVersion } from "../requests";

type Stop = { key: string; checkpoint?: Choice; minSec?: number; members: Choice[] };
type Detail =
  | { kind: "route"; row: S["RouteView"] }
  | { kind: "checkpoint"; row: S["CheckpointView"] }
  | { kind: "group"; row: S["GroupView"] };

const route = useRoute();
const router = useRouter();
const kind = computed<Detail["kind"]>(() =>
  route.path.startsWith("/inspection/checkpoints/")
    ? "checkpoint"
    : route.path.startsWith("/inspection/obj-groups/")
      ? "group"
      : "route",
);
const title = computed(
  () => ({ checkpoint: "打卡点", group: "点检对象组", route: "巡检路线" })[kind.value],
);
const tab = computed(
  () => ({ checkpoint: "checkpoints", group: "obj-groups", route: "routes" })[kind.value],
);
const id = computed(() => (typeof route.params.id === "string" ? route.params.id : undefined));
const back = computed(() => ({
  path: "/inspection/routes",
  query: { ...route.query, tab: tab.value },
}));
const code = ref("");
const name = ref("");
const layer = ref<S["CheckDefinition"]["layer"]>("PATROL");
const enabled = ref(true);
const location = ref<Choice>();
const owner = ref<Choice>();
const team = ref<Choice>();
const checkpoint = ref<Choice>();
const minimum = ref<number>();
const stops = ref<Stop[]>([]);
function addStop() {
  stops.value.push({ key: crypto.randomUUID(), members: [] });
}
const members = ref<Choice[]>([]);
const editing = ref(!id.value);
const validation = ref("");
const saved = ref("");
const { data, busy, failure, refresh } = useInspectionRead(
  () => (id.value ? { id: id.value, kind: kind.value } : undefined),
  async ({ id, kind }, signal): Promise<Detail> => {
    if (kind === "checkpoint") return { kind, row: await inspection.checkpoint(id, signal) };
    if (kind === "group") return { kind, row: await inspection.group(id, signal) };
    return { kind, row: await inspection.route(id, signal) };
  },
);
const operation = useInspectionWrite();
const { busy: saving, failure: saveFailure, conflict, missing } = operation;
const canEdit = computed(
  () => actionsInclude(data.value?.row, "edit") && validVersion(data.value?.row.version),
);
const orgs = useInspectionRead(
  () => (data.value && data.value.kind !== "checkpoint" ? true : undefined),
  (_, signal) => inspection.orgs(signal),
  false,
);
const ownerName = computed(
  () => orgs.data.value?.find((row) => row.id === data.value?.row.ownerOrgId)?.name,
);

function memberChoices(rows: S["EquipmentChoice"][] | undefined): Choice[] {
  return (rows ?? []).flatMap((row) =>
    row.equipmentId ? [{ id: row.equipmentId, label: equipmentLabel(row), selectable: true }] : [],
  );
}

function pointChoice(row?: S["CheckpointView"]) {
  return named(row?.id, row && label(row.code, row.name));
}

function fill() {
  const detail = data.value;
  if (!detail) return;
  code.value = detail.row.code ?? "";
  name.value = detail.row.name ?? "";
  enabled.value = detail.row.enabled === true;
  if (detail.kind === "checkpoint") {
    location.value = named(detail.row.locationId, detail.row.locationName);
    return;
  }
  if (detail.row.layer) layer.value = detail.row.layer;
  owner.value = named(detail.row.ownerOrgId, ownerName.value);
  if (detail.kind === "group") {
    checkpoint.value = pointChoice(detail.row.checkpoint);
    members.value = memberChoices(detail.row.equipments);
    return;
  }
  team.value = named(detail.row.teamOrgId, detail.row.teamName);
  minimum.value = detail.row.minPointIntervalSec ?? undefined;
  stops.value = (detail.row.points ?? []).map((stop) => ({
    key: stop.id ?? crypto.randomUUID(),
    checkpoint: pointChoice(stop.checkpoint),
    minSec: stop.minSecFromPrev ?? undefined,
    members: memberChoices(stop.equipments),
  }));
}

watch(data, fill);

function edit() {
  fill();
  editing.value = true;
  validation.value = saved.value = "";
  operation.reset();
}

function reload() {
  editing.value = !id.value;
  operation.reset();
  refresh();
}

function stopMove(index: number, delta: number) {
  const [stop] = stops.value.splice(index, 1);
  if (stop) stops.value.splice(index + delta, 0, stop);
}

function number(value?: number) {
  return typeof value === "number" ? value : undefined;
}

function submit() {
  if (id.value && !canEdit.value) return;
  const version = data.value?.row.version;
  const common = {
    version,
    code: code.value.trim(),
    name: name.value.trim(),
    enabled: enabled.value,
  };
  validation.value = "";
  const accepted = (result: { id?: string }) => {
    editing.value = false;
    saved.value = "保存成功。";
    if (!id.value && result.id) {
      void router.replace({
        path: "/inspection/" + tab.value + "/" + result.id,
        query: route.query,
      });
    } else refresh();
  };
  const invalid = (message: string) => {
    validation.value = message;
  };
  if (!common.code || !common.name) return invalid("请填写编码和名称。");
  if (kind.value === "checkpoint") {
    if (!location.value) return invalid("请选择打卡点位置。");
    const body = { ...common, locationId: location.value.id };
    void operation.submit(
      body,
      (key, signal) => inspection.saveCheckpoint(id.value, body, key, signal),
      accepted,
    );
    return;
  }
  if (!owner.value) return invalid("请选择属地。");
  const header = { ...common, ownerOrgId: owner.value.id, layer: layer.value };
  if (kind.value === "group") {
    if (!members.value.length) return invalid("请选择对象组设备。");
    const body = {
      ...header,
      checkpointId: checkpoint.value?.id,
      equipmentIds: members.value.map((row) => row.id),
    };
    void operation.submit(
      body,
      (key, signal) => inspection.saveGroup(id.value, body, key, signal),
      accepted,
    );
    return;
  }
  if (
    !team.value ||
    !stops.value.length ||
    stops.value.some((stop) => !stop.checkpoint || !stop.members.length)
  ) {
    return invalid("请选择班组，且每个路线点必须选择打卡点和至少一台设备。");
  }
  const body: S["RouteWrite"] = {
    ...header,
    teamOrgId: team.value.id,
    minPointIntervalSec: number(minimum.value),
    points: stops.value.flatMap((stop) =>
      stop.checkpoint
        ? [
            {
              checkpointId: stop.checkpoint.id,
              minSecFromPrev: number(stop.minSec),
              equipmentIds: stop.members.map((row) => row.id),
            },
          ]
        : [],
    ),
  };
  void operation.submit(
    body,
    (key, signal) => inspection.saveRoute(id.value, body, key, signal),
    accepted,
  );
}
</script>

<template>
  <div class="inspection-stack">
    <RouterLink
      :to="back"
      class="inspection-back"
      >返回{{ title }}列表</RouterLink
    >
    <section class="inspection-panel">
      <h1>{{ id ? ((missing ? undefined : data?.row.name) ?? title) : "新增" + title }}</h1>
      <p
        v-if="saved"
        role="status"
      >
        {{ saved }}
      </p>
      <p
        v-if="busy"
        role="status"
      >
        正在读取{{ title }}…
      </p>
      <p
        v-else-if="failure"
        role="alert"
      >
        {{ failure }}
        <button
          type="button"
          @click="reload"
        >
          重新读取
        </button>
      </p>
      <template v-else-if="data && !editing && !missing">
        <div class="inspection-line">
          <span>{{ data.row.code }}</span>
          <span>版本 {{ data.row.version ?? "—" }}</span>
          <span>{{ data.row.enabled ? "启用" : "停用" }}</span>
          <span v-if="ownerName">属地 · {{ ownerName }}</span>
          <button
            v-if="canEdit"
            type="button"
            @click="edit"
          >
            编辑
          </button>
        </div>
        <template v-if="data.kind === 'checkpoint'">
          <p>位置 · {{ data.row.locationName ?? "未返回名称" }}</p>
          <p>
            NFC · {{ data.row.bound ? "已绑定 · " + formatDateTime(data.row.boundAt) : "待绑定" }}
          </p>
          <p>标签由获权人员在受控终端扫描绑定。</p>
        </template>
        <template v-else>
          <p>层次 · {{ data.row.layer ? layers[data.row.layer] : "—" }}</p>
          <template v-if="data.kind === 'route'">
            <p>
              执行班组 · {{ data.row.teamName ?? "未返回名称"
              }}<span v-if="data.row.minPointIntervalSec != null">
                · 点间最短 {{ data.row.minPointIntervalSec }} 秒</span
              >
            </p>
            <ol>
              <li
                v-for="point in data.row.points"
                :key="point.id"
              >
                {{ point.checkpoint?.name ?? "点位名称暂不可用" }}
                <span v-if="point.minSecFromPrev != null">
                  · 距上一点至少 {{ point.minSecFromPrev }} 秒</span
                >
                <ul>
                  <li
                    v-for="item in point.equipments"
                    :key="item.equipmentId"
                  >
                    {{ equipmentLabel(item) }}
                  </li>
                </ul>
              </li>
            </ol>
          </template>
          <template v-else>
            <p>打卡点 · {{ data.row.checkpoint?.name ?? "未配置" }}</p>
            <ul>
              <li
                v-for="item in data.row.equipments"
                :key="item.equipmentId"
              >
                {{ equipmentLabel(item) }}
              </li>
            </ul>
          </template>
        </template>
      </template>
      <form
        v-else-if="editing && !missing"
        class="inspection-stack"
        @submit.prevent="submit"
      >
        <fieldset
          :disabled="saving || conflict"
          class="inspection-stack"
        >
          <div class="inspection-grid">
            <label
              >编码<input
                v-model.trim="code"
                maxlength="40"
                required
            /></label>
            <label
              >名称<input
                v-model.trim="name"
                maxlength="100"
                required
            /></label>
            <label v-if="kind !== 'checkpoint'"
              >层次
              <select v-model="layer">
                <option
                  v-for="(labelText, value) in layers"
                  :key="value"
                  :value="value"
                >
                  {{ labelText }}
                </option>
              </select>
            </label>
          </div>
          <template v-if="kind === 'checkpoint'">
            <p v-if="data?.kind === 'checkpoint' && data.row.bound">
              NFC 已绑定 · {{ location?.label }}。标签由受控终端管理。
            </p>
            <ReferencePicker
              v-else
              kind="location"
              caption="位置"
              :selected="location"
              @select="location = $event"
            />
          </template>
          <template v-else>
            <ReferencePicker
              kind="org"
              caption="属地单位"
              :selected="owner"
              @select="owner = $event"
            />
            <template v-if="kind === 'group'">
              <ReferencePicker
                kind="checkpoint"
                caption="打卡点"
                :selected="checkpoint"
                clearable
                @select="checkpoint = $event"
                @clear="checkpoint = undefined"
              />
              <EquipmentMembers v-model="members" />
            </template>
            <template v-else>
              <ReferencePicker
                kind="team"
                caption="执行班组"
                :selected="team"
                @select="team = $event"
              />
              <label
                >路线最短点间隔（秒）<input
                  v-model.number="minimum"
                  type="number"
                  min="0"
                  step="1"
              /></label>
              <fieldset
                v-for="(stop, index) in stops"
                :key="stop.key"
                class="inspection-stack"
              >
                <legend>第 {{ index + 1 }} 个打卡点</legend>
                <div class="inspection-line">
                  <button
                    type="button"
                    :disabled="index === 0"
                    @click="stopMove(index, -1)"
                  >
                    上移
                  </button>
                  <button
                    type="button"
                    :disabled="index + 1 === stops.length"
                    @click="stopMove(index, 1)"
                  >
                    下移
                  </button>
                  <button
                    type="button"
                    @click="stops.splice(index, 1)"
                  >
                    移除路线点
                  </button>
                </div>
                <ReferencePicker
                  kind="checkpoint"
                  caption="打卡点"
                  :selected="stop.checkpoint"
                  @select="stop.checkpoint = $event"
                />
                <label
                  >距上一点最短间隔（秒）<input
                    v-model.number="stop.minSec"
                    type="number"
                    min="0"
                    step="1"
                /></label>
                <EquipmentMembers v-model="stop.members" />
              </fieldset>
              <button
                type="button"
                @click="addStop"
              >
                添加路线点
              </button>
            </template>
          </template>
          <label
            ><input
              v-model="enabled"
              type="checkbox"
            />启用</label
          >
          <button
            type="submit"
            class="inspection-primary"
          >
            保存{{ title }}
          </button>
        </fieldset>
        <button
          v-if="id"
          type="button"
          :disabled="saving"
          @click="
            editing = false;
            operation.reset();
          "
        >
          取消编辑
        </button>
      </form>
      <p
        v-if="validation || saveFailure"
        role="alert"
      >
        {{ validation || saveFailure }}
      </p>
      <button
        v-if="conflict"
        type="button"
        @click="reload"
      >
        刷新原件
      </button>
    </section>
  </div>
</template>
