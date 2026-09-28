<script setup lang="ts">
import { computed, ref } from "vue";
import { useQuery, useQueryClient } from "@tanstack/vue-query";
import { useRoute, useRouter } from "vue-router";
import { ElMessage } from "element-plus";
import type { components } from "@/api/generated/schema";
import { attachPhoto, fileContentUrl, getDemoRequest, submitDemoRequest, uploadPhoto } from "@/api/demo";
import { errorMessage } from "@/api/problem";
import { hasAvailableAction } from "@/utils/actions";

type ActionInfo = components["schemas"]["ActionInfo"];
const route = useRoute();
const router = useRouter();
const queryClient = useQueryClient();
const id = computed(() => (typeof route.params.id === "string" ? route.params.id : ""));
const busy = ref(false);
const query = useQuery({
  queryKey: computed(() => ["demo", "request", id.value]),
  queryFn: () => getDemoRequest(id.value),
  enabled: computed(() => Boolean(id.value)),
});
const document = computed(() => query.data.value);
const actions = computed(() => document.value?.availableActions ?? []);
const canAttach = computed(() => hasAvailableAction(actions.value, "attachments"));

function formatDate(value: string | undefined): string {
  return value ? new Date(value).toLocaleString("zh-CN", { hour12: false }) : "—";
}

async function runAction(action: ActionInfo): Promise<void> {
  if (action.code !== "submit" || !document.value?.id || document.value.version === undefined) return;
  busy.value = true;
  try {
    await submitDemoRequest(document.value.id, document.value.version);
    await queryClient.invalidateQueries({ queryKey: ["demo", "request", id.value] });
    await queryClient.invalidateQueries({ queryKey: ["demo", "requests"] });
    ElMessage.success("已提交审批。");
  } catch (error) {
    ElMessage.error(errorMessage(error));
  } finally {
    busy.value = false;
  }
}

async function uploadAttachment(event: Event): Promise<void> {
  const input = event.target;
  if (!(input instanceof HTMLInputElement) || !input.files?.[0] || !document.value?.id) return;
  const file = input.files[0];
  busy.value = true;
  try {
    const uploaded = await uploadPhoto(file);
    if (!uploaded.id) throw new Error("服务器未返回文件编号。");
    await attachPhoto(document.value.id, uploaded.id);
    await queryClient.invalidateQueries({ queryKey: ["demo", "request", id.value] });
    ElMessage.success("照片已添加。");
  } catch (error) {
    ElMessage.error(errorMessage(error));
  } finally {
    input.value = "";
    busy.value = false;
  }
}
</script>

<template>
  <section
    v-if="document"
    class="detail-page"
  >
    <header class="page-header">
      <div>
        <p class="eyebrow">
          DEMO_REQ · {{ document.status }}
        </p>
        <h1 class="page-heading">
          {{ document.title }}
        </h1>
        <p class="page-note font-mono">
          {{ document.id }}
        </p>
      </div>
      <div class="header-actions">
        <el-button
          v-for="action in actions"
          :key="action.code"
          type="primary"
          :loading="busy"
          @click="runAction(action)"
        >
          {{ action.label }}
        </el-button>
        <label
          v-if="canAttach"
          class="upload-button"
          :aria-disabled="busy"
        >
          <input
            type="file"
            accept="image/*"
            :disabled="busy"
            @change="uploadAttachment"
          >
          添加照片
        </label>
        <el-button @click="router.push('/demo/requests')">
          返回列表
        </el-button>
      </div>
    </header>

    <div class="detail-grid">
      <section class="panel detail-section">
        <h2>基本信息</h2>
        <dl class="facts">
          <div><dt>状态</dt><dd>{{ document.status }}</dd></div>
          <div>
            <dt>创建时间</dt><dd class="font-mono">
              {{ formatDate(document.createdAt) }}
            </dd>
          </div>
          <div>
            <dt>说明</dt><dd class="description">
              {{ document.description || "—" }}
            </dd>
          </div>
        </dl>
      </section>

      <section class="panel detail-section">
        <h2>附件</h2>
        <ul
          v-if="document.attachments?.length"
          class="attachments"
        >
          <li
            v-for="file in document.attachments"
            :key="file.id"
            class="attachment-row"
          >
            <img
              v-if="file.id"
              :src="fileContentUrl(file.id, true)"
              :alt="`${file.originalName} 缩略图`"
            >
            <div class="attachment-info">
              <a
                v-if="file.id"
                :href="fileContentUrl(file.id)"
                target="_blank"
                rel="noopener noreferrer"
              >
                {{ file.originalName }}
              </a>
              <span class="page-note">{{ file.category }} · {{ file.mimeType }}</span>
            </div>
          </li>
        </ul>
        <p
          v-else
          class="page-note"
        >
          暂无附件。
        </p>
      </section>

      <section class="panel detail-section history-section">
        <h2>状态记录</h2>
        <el-table
          :data="document.stateLogs ?? []"
          size="small"
        >
          <el-table-column
            label="转换"
            min-width="190"
          >
            <template #default="scope">
              {{ scope.row.fromState || "—" }} → {{ scope.row.toState }}
            </template>
          </el-table-column>
          <el-table-column
            prop="event"
            label="动作"
            width="140"
          />
          <el-table-column
            label="时间"
            width="190"
          >
            <template #default="scope">
              <span class="font-mono">{{ formatDate(scope.row.occurredAt) }}</span>
            </template>
          </el-table-column>
        </el-table>
      </section>
    </div>
  </section>
  <section
    v-else
    class="loading-state"
  >
    <el-skeleton
      v-if="query.isLoading.value"
      :rows="5"
      animated
    />
    <el-alert
      v-else
      title="单据读取失败"
      type="error"
      :closable="false"
    />
  </section>
</template>

<style scoped>
.detail-page {
  display: grid;
  gap: 18px;
}

.page-header {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: 18px;
}

.eyebrow {
  margin: 0 0 7px;
  color: var(--c-text-2);
  font-family: var(--font-mono);
  font-size: 11px;
}

.header-actions {
  display: flex;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 8px;
}

.upload-button {
  display: inline-flex;
  min-height: 32px;
  align-items: center;
  padding: 0 12px;
  border: 1px solid var(--c-line-strong);
  border-radius: 3px;
  background: var(--c-surface);
  color: var(--c-text);
  cursor: pointer;
}

.upload-button[aria-disabled="true"] {
  cursor: wait;
  opacity: 0.6;
}

.upload-button input {
  position: absolute;
  width: 1px;
  height: 1px;
  overflow: hidden;
  clip-path: inset(50%);
}

.detail-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(300px, 0.8fr);
  gap: 14px;
}

.detail-section {
  min-width: 0;
  padding: 18px;
}

.detail-section h2 {
  margin: 0 0 16px;
  font-size: 15px;
  font-weight: 600;
}

.facts {
  display: grid;
  gap: 14px;
  margin: 0;
}

.facts > div {
  display: grid;
  grid-template-columns: 110px minmax(0, 1fr);
  gap: 10px;
}

.facts dt {
  color: var(--c-text-2);
}

.facts dd {
  min-width: 0;
  margin: 0;
}

.description {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}

.attachments {
  display: grid;
  gap: 12px;
  margin: 0;
  padding: 0;
  list-style: none;
}

.attachment-row {
  display: flex;
  align-items: center;
  gap: 12px;
}

.attachment-row img {
  width: 64px;
  height: 64px;
  border: 1px solid var(--c-line);
  object-fit: cover;
}

.attachment-info {
  display: grid;
  gap: 4px;
  min-width: 0;
  overflow-wrap: anywhere;
}

.history-section {
  grid-column: 1 / -1;
}

.loading-state {
  max-width: 900px;
}

@media (max-width: 850px) {
  .page-header {
    align-items: flex-start;
    flex-direction: column;
  }

  .header-actions {
    justify-content: flex-start;
  }

  .detail-grid {
    grid-template-columns: 1fr;
  }

  .history-section {
    grid-column: auto;
  }
}
</style>
