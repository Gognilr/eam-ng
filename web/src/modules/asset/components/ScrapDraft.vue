<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { useRouter } from "vue-router";
import { useQueryClient } from "@tanstack/vue-query";
import { createScrapDraft } from "@/api/asset";
import type { components } from "@/api/generated/schema";
import { ApiError, errorMessage } from "@/api/problem";
import { localRegisteredRoute } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";
import { assetLists, currentTag, useAssetAccess } from "../presentation";

const props = defineProps<{ equipment: components["schemas"]["EquipmentArchiveRef"] }>();
defineEmits<{ refresh: [] }>();
const router = useRouter();
const cache = useQueryClient();
const auth = useAuthStore();
const changes = useAssetAccess("change");
// 这是变动单的新建入口，不是修改设备状态的动作。保存后由变动详情重新读取可办动作。
const allowed = computed(() => changes.value && auth.can("asset:change:apply")
  && localRegisteredRoute(assetLists.change.path) && !!props.equipment.id
  && !!props.equipment.equipCode && props.equipment.version !== undefined);
const editing = ref(false);
const busy = ref(false);
const reason = ref("");
const plannedAt = ref("");
const error = ref("");
const checkList = ref(false);
const fieldErrors = ref<Record<string, string[]>>({});
let generation = 0;

function close(): void {
  editing.value = false;
  reason.value = "";
  plannedAt.value = "";
  error.value = "";
  fieldErrors.value = {};
}
watch(() => auth.user, () => {
  generation++;
  close();
  busy.value = false;
  checkList.value = false;
}, { deep: true, flush: "sync" });
onBeforeUnmount(() => { generation++; });

async function save(): Promise<void> {
  const equipmentId = props.equipment.id;
  if (!allowed.value || !equipmentId || !editing.value || checkList.value || busy.value) return;
  const note = reason.value.trim();
  fieldErrors.value = {};
  error.value = "";
  if (!note) {
    fieldErrors.value.reason = ["请填写报废原因。"];
    return;
  }
  const actor = auth.user;
  const started = generation;
  busy.value = true;
  try {
    const saved = await createScrapDraft(equipmentId, note, plannedAt.value || undefined);
    if (actor !== auth.user) return;
    void cache.invalidateQueries({ queryKey: ["asset", "list", "change"] });
    if (started !== generation || !allowed.value) return;
    const path = saved.id && localRegisteredRoute(assetLists.change.path + "/" + saved.id);
    // 创建没有客户端版本或幂等回执；结果不明时先核对列表，不盲目重复保存。
    checkList.value = true;
    if (!path || saved.changeType !== "SCRAP" || saved.equipmentId !== equipmentId) return;
    await router.push(path);
  } catch (cause) {
    if (started !== generation) return;
    // hardcode-ok: HTTP 4xx 为客户端请求错误，网络异常或服务端失败时不直接重试。
    if (cause instanceof ApiError && cause.status >= 400 && cause.status < 500) {
      error.value = errorMessage(cause);
      fieldErrors.value = cause.problem?.errors ?? {};
    } else {
      checkList.value = true;
    }
  } finally {
    if (started === generation) busy.value = false;
  }
}
</script>

<template>
  <section
    v-if="allowed"
    class="draft"
    aria-label="新建报废申请"
  >
    <div
      v-if="checkList && !busy"
      role="alert"
      class="tool-toolbar"
    >
      未能打开新草稿，请先核对申请记录，避免重复保存。
      <router-link :to="assetLists.change.path">
        查看变动申请
      </router-link>
    </div>
    <el-button
      v-else-if="!editing"
      v-auth="'asset:change:apply'"
      data-new-scrap
      @click="editing = true"
    >
      新建报废申请
    </el-button>
    <form
      v-else
      class="tool-form"
      @submit.prevent="save"
    >
      <h3>报废申请 · {{ equipment.equipCode }} / {{ currentTag(equipment) }}</h3>
      <p class="page-note">
        先保存草稿，核对后再提交审批。仅保存不会改变设备状态。
      </p>
      <label>
        <span>报废原因 <span
          class="tool-error"
          aria-hidden="true"
        >*</span></span>
        <textarea
          v-model="reason"
          aria-label="报废原因"
          required
          rows="3"
          :disabled="busy"
        />
        <small>{{ reason.length }} 字</small>
        <span
          v-if="fieldErrors.reason"
          class="tool-error"
          role="alert"
        >{{ fieldErrors.reason.join('；') }}</span>
      </label>
      <label>
        计划日期（选填）
        <input
          v-model="plannedAt"
          type="date"
          :disabled="busy"
        >
        <span
          v-if="fieldErrors.plannedAt"
          class="tool-error"
          role="alert"
        >{{ fieldErrors.plannedAt.join('；') }}</span>
      </label>
      <div
        v-if="error"
        class="tool-toolbar tool-error"
        role="alert"
      >
        {{ error }}
        <el-button @click="$emit('refresh')">
          刷新档案
        </el-button>
      </div>
      <div class="tool-toolbar">
        <el-button
          native-type="submit"
          type="primary"
          :loading="busy"
        >
          保存草稿并核对
        </el-button>
        <el-button
          :disabled="busy"
          @click="close"
        >
          返回档案
        </el-button>
      </div>
    </form>
  </section>
</template>

<style scoped>
.draft { margin-top: 16px; padding-top: 16px; border-top: 1px solid var(--c-line); }
h3, p { margin: 0; overflow-wrap: anywhere; }
form, label { display: grid; gap: 8px; }
form { gap: 14px; }
input, textarea { border: 1px solid var(--c-line-strong); background: var(--c-surface); color: var(--c-text); padding: 8px; }
textarea { resize: vertical; width: 100%; }
input { justify-self: start; }
</style>
