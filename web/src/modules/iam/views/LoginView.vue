<script setup lang="ts">
import { reactive, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import { ElMessage } from "element-plus";
import { errorMessage } from "@/api/problem";
import { login } from "@/api/auth";
import { useAuthStore } from "@/app/stores/auth";

const form = reactive({ username: "", password: "" });
const pending = ref(false);
const route = useRoute();
const router = useRouter();
const auth = useAuthStore();

async function submit(): Promise<void> {
  if (!form.username.trim() || !form.password) {
    ElMessage.warning("请输入账号和口令。");
    return;
  }
  pending.value = true;
  try {
    auth.setUser(await login(form.username.trim(), form.password));
    const requestedRedirect = route.query.redirect;
    const redirect =
      typeof requestedRedirect === "string" &&
      requestedRedirect.startsWith("/") &&
      !requestedRedirect.startsWith("//")
        ? requestedRedirect
        : "/";
    await router.replace(redirect);
  } catch (error) {
    ElMessage.error(errorMessage(error));
  } finally {
    pending.value = false;
  }
}
</script>

<template>
  <main class="login-page">
    <section class="login-panel panel">
      <div class="login-title">
        <p class="eyebrow">
          EAM · EQUIPMENT ASSET MANAGEMENT
        </p>
        <h1 class="page-heading">
          设备资产管理系统
        </h1>
        <p class="page-note">
          使用企业账号登录。
        </p>
      </div>
      <el-form
        label-position="top"
        @submit.prevent="submit"
      >
        <el-form-item label="账号">
          <el-input
            v-model="form.username"
            autocomplete="username"
            maxlength="100"
          />
        </el-form-item>
        <el-form-item label="口令">
          <el-input
            v-model="form.password"
            type="password"
            autocomplete="current-password"
            show-password
            @keyup.enter="submit"
          />
        </el-form-item>
        <el-button
          type="primary"
          class="login-submit"
          :loading="pending"
          @click="submit"
        >
          登录
        </el-button>
      </el-form>
    </section>
  </main>
</template>

<style scoped>
.login-page {
  display: grid;
  min-height: 100vh;
  place-items: center;
  padding: 24px;
  background: var(--c-ground);
}

.login-panel {
  width: min(100%, 420px);
  padding: 32px;
}

.login-title {
  margin-bottom: 28px;
}

.eyebrow {
  margin: 0 0 12px;
  color: var(--c-text-2);
  font-family: var(--font-mono);
  font-size: 11px;
  letter-spacing: 0.04em;
}

.login-submit {
  width: 100%;
  margin-top: 8px;
}
</style>
