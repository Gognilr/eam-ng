<script setup lang="ts">
import { ApiError, errorMessage } from "@/api/problem";

defineProps<{ allowed: boolean; loading: boolean; paused: boolean; error: unknown }>();
defineEmits<{ retry: [] }>();
</script>

<template>
  <p
    v-if="!allowed"
    role="alert"
  >
    当前账号没有此入口的查看权限，请从可用菜单进入。
  </p>
  <p
    v-else-if="paused"
    role="status"
  >
    网络已断开，恢复连接后再读取。
  </p>
  <p
    v-else-if="loading"
    role="status"
  >
    正在读取…
  </p>
  <div
    v-else-if="error"
    role="alert"
    class="tool-toolbar tool-error"
  >
    <span v-if="error instanceof ApiError && error.status === 404">记录不存在或已不在可查看的范围内。</span>
    <span v-else-if="error instanceof ApiError && error.status === 403">当前账号没有查看权限，请核对授权。</span>
    <span v-else>{{ errorMessage(error) }}</span>
    <el-button @click="$emit('retry')">
      重新读取
    </el-button>
  </div>
  <slot v-else />
</template>
