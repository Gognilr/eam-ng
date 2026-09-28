<script setup lang="ts">
import { computed, reactive, ref } from "vue";
import { useQuery } from "@tanstack/vue-query";
import { useRouter } from "vue-router";
import { ElMessage } from "element-plus";
import { errorMessage } from "@/api/problem";
import { createDemoRequest, listApprovers } from "@/api/demo";

const router = useRouter();
const form = reactive({ title: "", description: "", approverUserId: "" });
const pending = ref(false);
const approversQuery = useQuery({ queryKey: ["demo", "approvers"], queryFn: listApprovers });
const approvers = computed(() => approversQuery.data.value ?? []);

async function saveDraft(): Promise<void> {
  if (!form.title.trim() || !form.approverUserId) {
    ElMessage.warning("请填写标题并选择审批人。");
    return;
  }
  pending.value = true;
  try {
    const created = await createDemoRequest({
      title: form.title.trim(),
      description: form.description.trim() || undefined,
      approverUserId: form.approverUserId,
    });
    if (!created.id) throw new Error("服务器未返回单据编号。");
    ElMessage.success("草稿已保存。");
    await router.replace({ name: "demo-request-detail", params: { id: created.id } });
  } catch (error) {
    ElMessage.error(errorMessage(error));
  } finally {
    pending.value = false;
  }
}
</script>

<template>
  <section class="form-page">
    <header class="page-header">
      <div>
        <p class="eyebrow">
          DEMO · DRAFT
        </p>
        <h1 class="page-heading">
          新建示例单据
        </h1>
        <p class="page-note">
          新建后可在详情中添加照片，再按服务端返回的动作提交。
        </p>
      </div>
      <router-link
        to="/demo/requests"
        class="back-link"
      >
        返回列表
      </router-link>
    </header>

    <div class="panel form-panel">
      <el-form
        label-position="top"
        @submit.prevent="saveDraft"
      >
        <el-form-item
          label="标题"
          required
        >
          <el-input
            v-model="form.title"
            maxlength="200"
            show-word-limit
          />
        </el-form-item>
        <el-form-item label="说明">
          <el-input
            v-model="form.description"
            type="textarea"
            :rows="4"
            maxlength="4000"
            show-word-limit
          />
        </el-form-item>
        <el-form-item
          label="审批人"
          required
        >
          <el-select
            v-model="form.approverUserId"
            filterable
            :loading="approversQuery.isLoading.value"
            placeholder="请选择具备审批权限的账号"
            class="full-width"
          >
            <el-option
              v-for="approver in approvers"
              :key="approver.id"
              :label="`${approver.displayName}（${approver.username}）`"
              :value="approver.id"
            />
          </el-select>
          <p
            v-if="approversQuery.isError.value"
            class="field-error"
          >
            审批人列表读取失败，请重试。
          </p>
          <p
            v-else-if="!approversQuery.isLoading.value && approvers.length === 0"
            class="field-note"
          >
            当前没有可选审批人。
          </p>
        </el-form-item>
        <div class="form-actions">
          <el-button @click="router.back()">
            取消
          </el-button>
          <el-button
            type="primary"
            :loading="pending"
            @click="saveDraft"
          >
            保存草稿
          </el-button>
        </div>
      </el-form>
    </div>
  </section>
</template>

<style scoped>
.form-page {
  max-width: 940px;
}

.page-header {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  margin-bottom: 20px;
}

.eyebrow {
  margin: 0 0 7px;
  color: var(--c-text-2);
  font-family: var(--font-mono);
  font-size: 11px;
}

.back-link {
  color: var(--c-ink);
}

.form-panel {
  padding: 22px 24px;
}

.full-width {
  width: 100%;
}

.field-error {
  margin: 6px 0 0;
  color: var(--c-alarm);
  font-size: 12px;
}

.field-note {
  margin: 6px 0 0;
  color: var(--c-text-3);
  font-size: 12px;
}

.form-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  padding-top: 12px;
  border-top: 1px solid var(--c-line);
}
</style>
