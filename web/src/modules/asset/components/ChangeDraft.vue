<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from "vue";
import { useRouter } from "vue-router";
import { useQueryClient } from "@tanstack/vue-query";
import { client, unwrap } from "@/api/client";
import { getEquipment } from "@/api/asset";
import { ApiError, errorMessage, httpStatus } from "@/api/problem";
import type { components } from "@/api/generated/schema";
import { localRegisteredRoute } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";
import { assetLists, changeTypes, currentTag, unsealTargets, useAssetAccess, useStates } from "../presentation";
import { changeRequest } from "../change-draft";
import LedgerTree from "./LedgerTree.vue";

type S = components["schemas"];
const props = defineProps<{ equipment: S["EquipmentArchiveRef"] }>();
const auth = useAuthStore();
const cache = useQueryClient();
const router = useRouter();
const changes = useAssetAccess("change");
const allowed = computed(() => changes.value && auth.can("asset:change:apply") && localRegisteredRoute(assetLists.change.path)
  && !!props.equipment.id && props.equipment.version != null);
const editing = ref(false);
const busy = ref(false);
const type = ref("");
const target = ref<string>();
const owner = ref("");
const status = ref("");
const date = ref("");
const reason = ref("");
const notice = ref("");
const verifyList = ref(false);
const units = shallowRef<S["OrgUnitView"][]>([]);
const needLocation = computed(() => type.value === "INSTALL" || type.value === "TRANSFER");
const chooseOwner = computed(() => type.value === "REMOVE" ||
  (type.value === "TRANSFER" && !props.equipment.locationId && !target.value));
let request = new AbortController();
function reset() {
  request.abort();
  request = new AbortController();
  type.value = owner.value = status.value = reason.value = date.value = notice.value = "";
  target.value = undefined;
  busy.value = editing.value = verifyList.value = false;
  units.value = [];
}
watch(() => auth.user, reset, { deep: true, flush: "sync" });
watch(type, () => { target.value = undefined; status.value = owner.value = notice.value = ""; });
watch(target, () => { owner.value = ""; });
onBeforeUnmount(() => request.abort());
async function open() {
  if (!allowed.value) return;
  editing.value = true;
  if (!auth.can("sys:org:view")) return;
  const { signal } = request;
  try {
    const result = await client.GET("/api/v1/org/units", {
      params: { query: { includeDisabled: false } }, signal, cache: "no-store",
    }).then(unwrap);
    if (!signal.aborted) units.value = result;
  } catch {
    if (!signal.aborted) notice.value = "无法读取保管单位，请核实组织查看权限。";
  }
}
async function save() {
  const { signal } = request;
  const id = props.equipment.id;
  if (!id || !allowed.value || busy.value || !editing.value || verifyList.value) return;
  busy.value = true;
  notice.value = "";
  let sent = false;
  try {
    const form = { type: type.value, reason: reason.value, date: date.value, status: status.value,
      target: needLocation.value ? target.value : undefined, owner: chooseOwner.value ? owner.value : undefined };
    if (form.owner && !units.value.some(u => u.id === form.owner)) throw new Error("请重新选择保管单位。");
    const position = form.target ? await client.GET("/api/v1/asset/locations/{id}", {
      params: { path: { id: form.target } }, signal, cache: "no-store",
    }).then(unwrap) : undefined;
    const fresh = await getEquipment(id, signal);
    if (signal.aborted || !allowed.value) return;
    const body = changeRequest(props.equipment, fresh, form, position);
    sent = true;
    const saved = await client.POST("/api/v1/asset/changes", { body, signal }).then(unwrap);
    if (signal.aborted || !allowed.value) return;
    verifyList.value = true;
    void cache.invalidateQueries({ queryKey: ["asset", "list", "change"] });
    const path = saved.id && localRegisteredRoute(assetLists.change.path + "/" + saved.id);
    if (!path || saved.equipmentId !== id || saved.changeType !== body.changeType || saved.status !== "DRAFT"
      || (saved.fromLocationId ?? undefined) !== (fresh.locationId ?? undefined)
      || (saved.toLocationId ?? undefined) !== body.toLocationId || (saved.toOwnerOrgId ?? undefined) !== body.toOwnerOrgId) return;
    await router.push(path);
  } catch (e) {
    if (signal.aborted) return;
    if (sent && !(e instanceof ApiError && e.status >= httpStatus.badRequest && e.status < httpStatus.internalServerError)) verifyList.value = true;
    else notice.value = !sent && e instanceof Error && !(e instanceof ApiError) ? e.message : errorMessage(e);
  } finally { if (!signal.aborted) busy.value = false; }
}
</script>
<template>
  <section
    v-if="allowed"
    class="change"
    aria-label="新建设备变动申请"
  >
    <p
      v-if="verifyList"
      role="alert"
    >
      请先核对申请记录，避免重复保存。
      <router-link :to="assetLists.change.path">
        变动申请
      </router-link>
    </p>
    <el-button
      v-else-if="!editing"
      v-auth="'asset:change:apply'"
      @click="open"
    >
      申请拆装、调拨、封存或启封
    </el-button>
    <form
      v-else
      @submit.prevent="save"
    >
      <fieldset :disabled="busy">
        <legend>{{ equipment.equipCode }} · {{ currentTag(equipment) }} · 保存草稿后再核对提交</legend>
        <label>变动类型<select
          v-model="type"
          required
        >
          <option value="">请选择</option>
          <option
            v-for="key in ['INSTALL','REMOVE','TRANSFER','SEAL','UNSEAL']"
            :key="key"
            :value="key"
          >{{ changeTypes.get(key) }}</option>
        </select></label>
        <label v-if="type === 'UNSEAL'">启封后状态<select
          v-model="status"
          required
        >
          <option
            v-for="key in unsealTargets"
            :key="key"
            :value="key"
          >{{ useStates.get(key) }}</option>
        </select></label>
        <div
          v-if="needLocation && auth.can('asset:location:view')"
          class="positions"
        >
          选择目标位号，审批执行时再核对占用情况。
          <LedgerTree
            kind="location"
            :selected="target"
            @select="target = $event"
          />
          <button
            v-if="target"
            type="button"
            @click="target = undefined"
          >
            清除目标位号
          </button>
        </div>
        <p v-else-if="needLocation">
          当前账号没有位置查看权限。
        </p>
        <label v-if="chooseOwner">保管单位<select
          v-model="owner"
          :required="type === 'TRANSFER'"
        >
          <option value="">{{ type === 'REMOVE' ? '保留原单位' : '请选择保管单位或目标位号' }}</option>
          <option
            v-for="unit in units"
            :key="unit.id"
            :value="unit.id"
          >{{ unit.name }} · {{ unit.code }}</option>
        </select></label>
        <label>变动原因<textarea
          v-model="reason"
          required
          rows="3"
        /></label>
        <label>计划日期（选填）<input
          v-model="date"
          type="date"
        ></label>
        <p
          v-if="notice"
          role="alert"
        >
          {{ notice }}
        </p>
        <div>
          <el-button
            native-type="submit"
            type="primary"
            :loading="busy"
          >
            保存草稿并核对
          </el-button>
          <el-button
            :disabled="busy"
            @click="reset"
          >
            取消
          </el-button>
        </div>
      </fieldset>
    </form>
  </section>
</template>
<style scoped>
.change { border-top: 1px solid var(--c-line); padding-top: 14px; }
fieldset, label { display: grid; gap: 8px; }
fieldset { border: 0; max-width: 640px; }
.positions { max-height: 340px; overflow: auto; }
input, select, textarea { padding: 8px; border: 1px solid var(--c-line-strong); color: inherit; background: var(--c-surface); }
</style>
