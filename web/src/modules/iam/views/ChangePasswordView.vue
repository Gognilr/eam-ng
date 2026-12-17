<script setup lang="ts">
import { reactive, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import { ElMessage } from "element-plus";
import { changePassword } from "@/api/auth";
import { errorMessage } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";
import { localWorkspaceRedirect, registerMenuRoutes } from "@/app/router";

const form = reactive({ currentPassword: "", newPassword: "", confirmPassword: "" });
const pending = ref(false);
const auth = useAuthStore();
const route = useRoute();
const router = useRouter();

async function submit(): Promise<void> {
  const origin = auth.user;
  if (!origin?.id || pending.value) return;
  const passwordRoute = route.fullPath;
  const requested = route.query.redirect;
  if (form.newPassword !== form.confirmPassword) {
    ElMessage.warning("两次输入的新口令不一致。");
    return;
  }
  pending.value = true;
  try {
    await changePassword(form.currentPassword, form.newPassword);
    if (auth.user !== origin || route.fullPath !== passwordRoute) return;
    const user = await auth.loadCurrentUser();
    if (route.fullPath !== passwordRoute || auth.user?.id !== user.id) return;
    if (user.mustChangePassword !== false) {
      throw new Error("当前会话尚未确认已解除改密要求，请重新登录后核对。");
    }
    registerMenuRoutes(user.menus);
    const destination = user.id === origin.id ? localWorkspaceRedirect(requested) : undefined;
    const fallback = localWorkspaceRedirect(user.menus?.[0]?.routePath) ?? "/";
    ElMessage.success("口令已更新。");
    await router.replace(destination ?? fallback);
  } catch (error) {
    ElMessage.error(errorMessage(error));
  } finally {
    pending.value = false;
  }
}
</script>

<template>
  <main class="password-page">
    <section class="password-panel panel">
      <h1 class="page-heading">
        修改口令
      </h1>
      <p class="page-note">
        首次登录或口令到期后，需要先更新口令。
      </p>
      <el-form
        label-position="top"
        @submit.prevent="submit"
      >
        <el-form-item label="当前口令">
          <el-input
            v-model="form.currentPassword"
            type="password"
            autocomplete="current-password"
            show-password
          />
        </el-form-item>
        <el-form-item label="新口令">
          <el-input
            v-model="form.newPassword"
            type="password"
            autocomplete="new-password"
            show-password
          />
        </el-form-item>
        <el-form-item label="确认新口令">
          <el-input
            v-model="form.confirmPassword"
            type="password"
            autocomplete="new-password"
            show-password
          />
        </el-form-item>
        <el-button
          type="primary"
          :loading="pending"
          @click="submit"
        >
          保存
        </el-button>
      </el-form>
    </section>
  </main>
</template>

<style scoped>
.password-page {
  display: grid;
  min-height: 100vh;
  place-items: center;
  padding: 24px;
}

.password-panel {
  width: min(100%, 520px);
  padding: 32px;
}
</style>
