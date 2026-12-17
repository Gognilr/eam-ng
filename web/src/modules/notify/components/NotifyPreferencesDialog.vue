<script setup lang="ts">
import { computed, onMounted, ref } from "vue";
import { listNotifyPreferences, saveNotifyPreferences } from "@/api/notify";
import { errorMessage } from "@/api/problem";

const emit = defineEmits<{ close: [] }>();
const fields = [
  { category: "DUE", label: "到期提醒 App 推送" },
  { category: "RESULT", label: "结果通知 App 推送" },
] as const;
type Settings = Record<(typeof fields)[number]["category"], boolean>;
const baseline = ref<Settings>();
const draft = ref<Settings>();
const loading = ref(false);
const saving = ref(false);
const failure = ref("");
const changes = computed(() => fields.filter(({ category }) =>
  draft.value && baseline.value && draft.value[category] !== baseline.value[category]));

async function read(): Promise<void> {
  if (loading.value) return;
  loading.value = true;
  failure.value = "";
  try {
    const rows = await listNotifyPreferences();
    // 服务端仅在没有该类别记录时默认接收；已保存的空渠道列表表示不接收。
    const enabled = (category: keyof Settings): boolean => {
      const row = rows.find((item) => item.category === category);
      return row === undefined || row.channels?.includes("APP") === true;
    };
    baseline.value = { DUE: enabled("DUE"), RESULT: enabled("RESULT") };
    draft.value = { ...baseline.value };
  } catch (error) {
    failure.value = errorMessage(error);
  } finally {
    loading.value = false;
  }
}

async function save(): Promise<void> {
  if (!baseline.value || !draft.value || !changes.value.length || saving.value) return;
  const edited = draft.value;
  const payload = changes.value.map(({ category }) => ({ category, channels: edited[category] ? ["APP"] : [] }));
  saving.value = true;
  failure.value = "";
  try {
    await saveNotifyPreferences(payload);
    emit("close");
  } catch (error) {
    failure.value = errorMessage(error);
  } finally {
    saving.value = false;
  }
}
onMounted(read);
</script>

<template>
  <el-dialog
    :model-value="true"
    title="通知设置"
    width="min(430px, 94vw)"
    :show-close="!saving"
    :close-on-press-escape="!saving"
    :close-on-click-modal="!saving"
    @update:model-value="(visible: boolean) => !visible && !saving && emit('close')"
  >
    <p
      v-if="loading"
      role="status"
    >
      读取通知设置中…
    </p>
    <template v-else-if="draft">
      <p class="dialog-note">
        紧急和待办通知不能关闭。可选择是否接收到期提醒和结果通知的 App 推送。
      </p>
      <div class="preference-list">
        <el-checkbox
          v-for="field in fields"
          :key="field.category"
          v-model="draft[field.category]"
          :disabled="saving"
        >
          {{ field.label }}
        </el-checkbox>
      </div>
    </template>
    <el-alert
      v-if="failure"
      :title="failure"
      type="error"
      :closable="false"
    />
    <el-button
      v-if="failure && !draft"
      @click="read"
    >
      重新读取
    </el-button>
    <template #footer>
      <el-button
        :disabled="saving"
        @click="emit('close')"
      >
        取消
      </el-button>
      <el-button
        type="primary"
        :disabled="!changes.length || saving"
        :loading="saving"
        @click="save"
      >
        保存
      </el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.dialog-note { margin: 0 0 16px; color: var(--c-text-2); line-height: 1.7; }
.preference-list { display: grid; gap: 8px; }
</style>
