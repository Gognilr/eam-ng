<script setup lang="ts">
import { reactive, ref } from "vue";
import { useRouter } from "vue-router";
import { ElMessage } from "element-plus";
import { changePassword } from "@/api/auth";
import { errorMessage } from "@/api/problem";
import { useAuthStore } from "@/app/stores/auth";

const form = reactive({ currentPassword: "", newPassword: "", confirmPassword: "" });
const pending = ref(false);
const auth = useAuthStore();
const router = useRouter();

async function submit(): Promise<void> {
  if (form.newPassword !== form.confirmPassword) {
    ElMessage.warning("两次输入的新口令不一致。");
    return;
  }
  pending.value = true;
  try {
    await changePassword(form.currentPassword, form.newPassword);
    const user = await auth.loadCurrentUser();
    ElMessage.success("口令已更新。");
    await router.replace(user.menus?.[0]?.routePath ?? "/");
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
