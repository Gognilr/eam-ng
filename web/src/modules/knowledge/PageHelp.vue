<script setup lang="ts">
import { ref, watch } from "vue";
import { useRoute } from "vue-router";
import { useAuthStore } from "@/app/stores/auth";
import { kb, read, write, type Models } from "./work";
const route = useRoute();
const auth = useAuthStore();
const topics = ref<Models["Edition"][]>([]);
const notes = ref<Models["Edition"][]>([]);
const open = ref(false);
const error = ref("");
let epoch = 0;
watch([() => route.name, () => auth.user], async (_, __, invalidate) => {
  const token = ++epoch;
  invalidate(() => { epoch++; });
  topics.value = []; notes.value = []; open.value = false; error.value = "";
  if (!auth.user?.id) return;
  const [helps, changes] = await Promise.all([
    read<Models["Edition"][]>(kb + "help?page=" + encodeURIComponent(String(route.name))).catch(() => []),
    read<Models["Edition"][]>(kb + "release-notes/unread").catch(() => []),
  ]);
  if (epoch === token) { topics.value = helps; notes.value = changes; }
}, { deep: true, immediate: true, flush: "sync" });
async function dismiss() {
  const token = epoch;
  try {
    for (const note of notes.value) {
      if (token !== epoch) return;
      await write(kb + "release-notes/" + note.id + "/actions/mark-read", {});
      notes.value = notes.value.filter(row => row.id !== note.id);
    }
  } catch { error.value = "未能保存已读状态，请刷新后重试。"; }
}
</script>
<template>
  <el-button
    v-if="topics.length"
    text
    aria-label="当前页面帮助"
    @click="open = true"
  >
    ?
  </el-button>
  <el-drawer
    v-model="open"
    title="操作帮助"
    destroy-on-close
  >
    <article
      v-for="topic in topics"
      :key="topic.id"
    >
      <h3>{{ topic.title }}</h3>
      <p style="white-space: pre-wrap">
        {{ topic.body }}
      </p>
      <video
        v-if="topic.mime === 'video/mp4'"
        width="100%"
        controls
        preload="metadata"
        :poster="topic.posterId ? '/api/v1/file/files/' + topic.posterId + '/content' : undefined"
        :src="'/api/v1/file/files/' + topic.fileId + '/content'"
      />
      <router-link :to="'/knowledge/documents/' + topic.id">
        查看原版
      </router-link>
    </article>
  </el-drawer>
  <el-dialog
    :model-value="!!notes.length"
    title="本次更新"
    :show-close="false"
    :close-on-click-modal="false"
    :close-on-press-escape="false"
  >
    <article
      v-for="row in notes"
      :key="row.id"
    >
      <h3>{{ row.title }}</h3><p>{{ row.body }}</p>
    </article>
    <p
      v-if="error"
      role="alert"
    >
      {{ error }}
    </p>
    <el-button @click="dismiss">
      已了解并关闭
    </el-button>
  </el-dialog>
</template>
