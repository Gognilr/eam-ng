<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref, shallowRef, watch } from "vue";
import { type EquipmentBasicsChange, readEquipmentBasics, saveEquipmentBasics } from "@/api/equipment-basics";
import type { components } from "@/api/generated/schema";
import { ApiError } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";
import { assetUuid } from "../history-display";

type Archive = components["schemas"]["EquipmentArchiveRef"];
type Snapshot = { id: string; version: number; code: string; name: string; remark: string | null };
const http = { conflict: 409, badRequest: 400, invalid: 422, forbidden: 403, notFound: 404 } as const;
const props = defineProps<{ equipment: Archive }>();
const emit = defineEmits<{ verified: [archive: Archive] }>();
const auth = useAuthStore();
const id = computed(() => assetUuid(props.equipment.id));
const actor = computed(() => assetUuid(auth.user?.id));
// hardcode-ok: Q-542 的版本、名称、备注接口约束，不是前端业务策略。
const maxVersion = 2_147_483_647, maxName = 100, maxRemark = 500;
function snapshot(value: Archive | undefined, target: string): Snapshot | undefined {
  const version = value?.version;
  if (!value || value.id !== target || typeof version !== "number" || !Number.isInteger(version)
    || version < 0 || version > maxVersion || !value.equipCode?.trim() || !value.name?.trim()
    || (value.remark != null && typeof value.remark !== "string")) return;
  return { id: target, code: value.equipCode, version, name: value.name, remark: value.remark ?? null };
}
function canEdit(archive: Archive) {
  // 这里只接普通当前档案。已报废档案仍可阅读，不增加维护入口；实际授权始终来自 edit。
  return archive.useStatus !== "SCRAPPED" && archive.availableActions?.some((action) => action.code === "edit");
}
const allowed = computed(() => !!id.value && !!actor.value && auth.can("asset:equipment:view")
  && auth.can("asset:equipment:edit") && canEdit(props.equipment));
const open = ref(false);
const busy = ref(false);
const stage = ref<"edit" | "review" | "compare">("edit");
const original = shallowRef<Snapshot>();
const latest = shallowRef<Snapshot>();
const draft = reactive({ name: "", remark: "" });
const issue = ref("");
const notice = ref("");
let active: AbortController | undefined;

function clearValues() {
  original.value = undefined;
  latest.value = undefined;
  draft.name = "";
  draft.remark = "";
}
function reset() {
  active?.abort();
  active = undefined;
  clearValues();
  open.value = false;
  busy.value = false;
  stage.value = "edit";
  issue.value = "";
  notice.value = "";
}
watch([id, () => props.equipment.version, () => props.equipment.availableActions, () => auth.user],
  reset, { deep: true, flush: "sync" });
onBeforeUnmount(reset);

function close() {
  // 保存已主动关窗，离场动画结束时的重复关闭不能清掉核对结果。
  if (open.value && !busy.value) reset();
}
function begin() {
  const controller = new AbortController();
  active = controller;
  busy.value = true;
  return controller;
}
function stillCurrent(controller: AbortController, recordId: string) {
  return active === controller && open.value && allowed.value && id.value === recordId;
}
function finish(controller: AbortController) {
  if (active !== controller) return;
  active = undefined;
  busy.value = false;
}
function isUnavailable(error: unknown) {
  return error instanceof ApiError && (error.status === http.forbidden || error.status === http.notFound);
}
function withoutScope() {
  clearValues();
  stage.value = "edit";
  issue.value = "当前档案已不在可维护范围内。请关闭后重新从台账进入。";
}
async function load(id: string, signal: AbortSignal) {
  const archive = await readEquipmentBasics(id, signal);
  const fields = snapshot(archive, id);
  if (!fields) throw new Error("无法核对原实物档案。");
  return { archive, fields };
}
async function start() {
  const target = id.value;
  if (!allowed.value || !target || busy.value) return;
  reset();
  open.value = true;
  const controller = begin();
  try {
    const { archive, fields } = await load(target, controller.signal);
    if (!stillCurrent(controller, target)) return;
    if (!canEdit(archive) || fields.version === maxVersion) {
      withoutScope();
      return;
    }
    original.value = fields;
    draft.name = fields.name;
    draft.remark = fields.remark ?? "";
  } catch (error) {
    if (!stillCurrent(controller, target)) return;
    if (isUnavailable(error)) withoutScope();
    else issue.value = "未能读取当前实物档案，请关闭后重新读取。";
  } finally {
    finish(controller);
  }
}
const changed = computed<EquipmentBasicsChange | undefined>(() => {
  const current = original.value;
  if (!current) return undefined;
  const body: EquipmentBasicsChange = { version: current.version };
  if (draft.name !== current.name) body.name = draft.name;
  if (draft.remark !== (current.remark ?? "")) body.remark = draft.remark === "" ? null : draft.remark;
  if (body.name !== undefined || body.remark !== undefined) return body;
  return undefined;
});
const wanted = computed(() => [
  ...(changed.value?.name === undefined ? [] : [{
    label: "设备名称", before: original.value?.name, after: changed.value.name, actual: latest.value?.name,
  }]),
  ...(changed.value?.remark === undefined ? [] : [{
    label: "设备备注", before: original.value?.remark, after: changed.value.remark, actual: latest.value?.remark,
  }]),
]);

function review() {
  if (!allowed.value || busy.value || stage.value !== "edit" || !original.value) return;
  issue.value = "";
  if (!draft.name.trim()) issue.value = "请填写设备名称。";
  else if (draft.name.length > maxName || draft.remark.length > maxRemark) issue.value = "设备名称或备注超过允许长度。";
  else if (!changed.value) issue.value = "没有需要保存的修改。";
  else stage.value = "review";
}
async function compare(controller: AbortController, target: string) {
  try {
    const { archive, fields } = await load(target, controller.signal);
    if (!stillCurrent(controller, target)) return;
    if (!canEdit(archive)) withoutScope();
    else latest.value = fields;
  } catch (error) {
    if (!stillCurrent(controller, target)) return;
    if (isUnavailable(error)) withoutScope();
    else issue.value += " 当前档案读取失败，可再次读取；不会自动提交。";
  }
}
async function refreshComparison() {
  const target = original.value?.id;
  if (!allowed.value || !target || busy.value || stage.value !== "compare") return;
  latest.value = undefined;
  const controller = begin();
  try {
    await compare(controller, target);
  } finally {
    finish(controller);
  }
}

async function confirm() {
  const record = original.value;
  const change = changed.value;
  if (!allowed.value || stage.value !== "review" || !record || !change || busy.value) return;
  issue.value = "";
  const controller = begin();
  try {
    const receipt = await saveEquipmentBasics(record.id, change, controller.signal);
    if (!stillCurrent(controller, record.id)) return;
    if (receipt?.equipmentId !== record.id || receipt.version !== record.version + 1) {
      stage.value = "compare";
      issue.value = "未能确认保存回执。请先读取当前档案，不要重复提交。";
      return;
    }
    try {
      const { archive, fields } = await load(record.id, controller.signal);
      if (!stillCurrent(controller, record.id)) return;
      const expectedName = change.name ?? record.name;
      const expectedRemark = change.remark === undefined ? record.remark : change.remark;
      if (fields.version === receipt.version && fields.name === expectedName && fields.remark === expectedRemark) {
        reset();
        notice.value = `已保存并核对档案版本 ${fields.version}。`;
        emit("verified", archive);
        return;
      }
      stage.value = "compare";
      issue.value = "服务器已回执保存，但当前档案与回执不一致。请核对最新内容，不要重复提交。";
      latest.value = fields;
    } catch (error) {
      if (!stillCurrent(controller, record.id)) return;
      if (isUnavailable(error)) withoutScope();
      else {
        stage.value = "compare";
        issue.value = "服务器已回执保存，但未能重新读取档案。请先核对实际结果。";
      }
    }
  } catch (error) {
    if (!stillCurrent(controller, record.id)) return;
    if (isUnavailable(error)) withoutScope();
    else if (error instanceof ApiError && error.status === http.conflict) {
      stage.value = "compare";
      issue.value = "保存发生冲突，未覆盖当前档案。请核对当前内容与本次草稿。";
      await compare(controller, record.id);
    } else if (error instanceof ApiError && (error.status === http.badRequest || error.status === http.invalid)) {
      stage.value = "edit";
      issue.value = error.problem?.detail ?? "输入未通过校验，请修改后重新核对。";
    } else {
      stage.value = "compare";
      issue.value = "未能确认保存结果。请先读取当前档案，不要重复提交。";
    }
  } finally {
    finish(controller);
  }
}
</script>

<template>
  <section
    v-if="allowed"
    class="basics-edit"
  >
    <el-button
      data-equipment-basics-open
      aria-haspopup="dialog"
      @click="start"
    >
      维护名称与备注
    </el-button>
    <p
      v-if="notice"
      role="status"
    >
      {{ notice }}
    </p>
    <el-dialog
      :model-value="open"
      title="维护名称与备注"
      width="min(600px, 94vw)"
      :show-close="!busy"
      :close-on-click-modal="!busy"
      :close-on-press-escape="!busy"
      destroy-on-close
      @update:model-value="(visible: boolean) => { if (!visible) close(); }"
    >
      <div data-page-code="asset.equipment.form">
        <p
          v-if="issue"
          role="alert"
          class="tool-error"
        >
          {{ issue }}
        </p>
        <p
          v-if="busy && !original"
          role="status"
        >
          正在核对实物档案…
        </p>
        <template v-if="original">
          <p class="page-note target">
            实物 <strong class="font-mono">{{ original.code }}</strong>
            <span>原版本 {{ original.version }}</span>
            <span v-if="latest">当前版本 {{ latest.version }}</span>
          </p>
          <form
            v-if="stage === 'edit'"
            class="edit-form"
            @submit.prevent="review"
          >
            <label>
              <span>设备名称（必填）</span>
              <input
                v-model="draft.name"
                aria-label="设备名称"
                :maxlength="maxName"
                :disabled="busy"
              >
            </label>
            <label>
              <span>设备备注</span>
              <textarea
                v-model="draft.remark"
                aria-label="设备备注"
                rows="4"
                :maxlength="maxRemark"
                :disabled="busy"
              />
              <small>{{ draft.remark.length }} / {{ maxRemark }}；清空原备注并确认后，备注将不再登记。</small>
            </label>
            <el-button
              data-equipment-basics-review
              type="primary"
              native-type="submit"
              :disabled="busy"
              @click.prevent="review"
            >
              核对修改
            </el-button>
          </form>
          <dl
            v-else
            class="changes"
            aria-label="核对名称与备注变更"
          >
            <div
              v-for="change in wanted"
              :key="change.label"
            >
              <dt>{{ change.label }}</dt>
              <dd>
                <span>读取时</span>
                <span>{{ change.before || '未登记' }}</span>
              </dd>
              <dd v-if="latest">
                <span>当前档案</span>
                <span>{{ change.actual || '未登记' }}</span>
              </dd>
              <dd>
                <span>{{ stage === 'compare' ? '本次草稿' : '拟保存' }}</span>
                <strong>{{ change.after ?? '清空备注' }}</strong>
              </dd>
            </div>
          </dl>
          <p
            v-if="stage === 'compare' && latest"
            class="page-note"
          >
            草稿不会自动提交。确认差异后，如需继续，关闭此窗口，再按最新档案编辑。
          </p>
        </template>
      </div>
      <template #footer>
        <el-button
          data-equipment-basics-close
          :disabled="busy"
          @click="close"
        >
          {{ stage === 'compare' || !original ? '关闭' : '取消' }}
        </el-button>
        <template v-if="original && stage === 'review'">
          <el-button
            :disabled="busy"
            @click="stage = 'edit'"
          >
            返回修改
          </el-button>
          <el-button
            data-equipment-basics-confirm
            type="primary"
            :disabled="busy"
            :loading="busy"
            @click="confirm"
          >
            确认保存
          </el-button>
        </template>
        <el-button
          v-if="original && stage === 'compare'"
          :loading="busy"
          :disabled="busy"
          @click="refreshComparison"
        >
          读取当前档案
        </el-button>
      </template>
    </el-dialog>
  </section>
</template>

<style scoped>
.basics-edit { min-width: 0; }
.target { display: flex; flex-wrap: wrap; gap: 6px 12px; }
.edit-form { display: grid; justify-items: start; gap: 12px; margin-top: 12px; }
.edit-form label { width: 100%; display: grid; gap: 4px; color: var(--c-text); }
.edit-form input, .edit-form textarea { width: 100%; padding: 8px; border: 1px solid var(--c-line-strong); border-radius: 3px; background: var(--c-surface); color: var(--c-text); }
.edit-form small, .changes dd span:first-child { color: var(--c-text-2); }
.edit-form textarea { resize: vertical; }
.changes { margin: 12px 0 0; }
.changes > div { padding: 10px 0; border-top: 1px solid var(--c-line); }
.changes dt { margin-bottom: 6px; font-weight: 700; }
.changes dd { display: grid; grid-template-columns: 80px 1fr; gap: 8px; margin: 0; white-space: pre-wrap; overflow-wrap: anywhere; }
</style>
