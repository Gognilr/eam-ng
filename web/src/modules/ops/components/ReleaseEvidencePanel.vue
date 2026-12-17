<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from "vue";
import { onlineManager, useQuery } from "@tanstack/vue-query";
import { getMigrationEvidence, getReleaseHistory } from "@/api/release-evidence";
import { useAuthStore } from "@/app/stores/auth";
import { formatDateTime } from "@/utils/date-time";

const auth = useAuthStore();
const releasesActor = computed(() => auth.can("ops:health:view") ? auth.user?.id : undefined);
const migrationsActor = computed(() => auth.can("ops:migration:view") ? auth.user?.id : undefined);
const online = ref(onlineManager.isOnline() && navigator.onLine);
const unsubscribe = onlineManager.subscribe((value) => { online.value = value; });
onBeforeUnmount(unsubscribe);
const releaseHistory = useQuery({
  queryKey: computed(() => ["ops", "release-evidence", "releases", releasesActor.value] as const),
  queryFn: ({ queryKey: [, , , owner], signal }) => {
    if (!owner) throw new Error("未授权查看发布历史。");
    return getReleaseHistory(signal);
  },
  enabled: computed(() => !!releasesActor.value && online.value),
  staleTime: 0, gcTime: 0, refetchOnMount: "always",
});
const migrationEvidence = useQuery({
  queryKey: computed(() => ["ops", "release-evidence", "migrations", migrationsActor.value] as const),
  queryFn: ({ queryKey: [, , , owner], signal }) => {
    if (!owner) throw new Error("未授权查看启动迁移快照。");
    return getMigrationEvidence(signal);
  },
  enabled: computed(() => !!migrationsActor.value && online.value),
  staleTime: 0, gcTime: 0, refetchOnMount: "always",
});
const releases = computed(() => releasesActor.value && online.value && releaseHistory.isSuccess.value
  && !releaseHistory.isPaused.value && !releaseHistory.isFetching.value ? releaseHistory.data.value : undefined);
const migration = computed(() => migrationsActor.value && online.value && migrationEvidence.isSuccess.value
  && !migrationEvidence.isPaused.value && !migrationEvidence.isFetching.value ? migrationEvidence.data.value : undefined);
</script>

<template>
  <section
    v-if="releasesActor"
    aria-labelledby="release-evidence-history"
  >
    <h2 id="release-evidence-history">
      发布与启动历史
    </h2>
    <p>记录启动过的发布版本，不表示升级或回滚已完成验收。</p>
    <p
      v-if="!online || releaseHistory.isPaused.value"
      role="status"
    >
      网络已断开，发布历史未确认。
    </p>
    <p
      v-else-if="releaseHistory.isFetching.value || releaseHistory.isPending.value"
      role="status"
    >
      正在读取发布历史…
    </p>
    <p
      v-else-if="releaseHistory.isError.value"
      role="alert"
    >
      未能读取发布历史。
    </p>
    <el-table
      v-else-if="releases?.length"
      :data="releases"
      size="small"
    >
      <el-table-column label="发布版本">
        <template #default="{ row }">
          {{ row.releaseVersion ?? "未提供" }}
        </template>
      </el-table-column>
      <el-table-column label="上次版本">
        <template #default="{ row }">
          {{ row.previousVersion ?? "未提供" }}
        </template>
      </el-table-column>
      <el-table-column label="构建时间（北京时间）">
        <template #default="{ row }">
          {{ formatDateTime(row.buildTime, "未提供") }}
        </template>
      </el-table-column>
      <el-table-column label="首次启动（北京时间）">
        <template #default="{ row }">
          {{ formatDateTime(row.firstStartedAt, "未提供") }}
        </template>
      </el-table-column>
      <el-table-column label="提交">
        <template #default="{ row }">
          {{ row.gitCommit ?? "未提供" }}
        </template>
      </el-table-column>
    </el-table>
    <p
      v-else-if="releases"
      role="status"
    >
      尚无发布记录。
    </p>
    <el-button
      v-if="online && releaseHistory.isError.value"
      text
      @click="releaseHistory.refetch()"
    >
      重试读取发布历史
    </el-button>
  </section>
  <section
    v-if="migrationsActor"
    aria-labelledby="release-evidence-migration"
  >
    <h2 id="release-evidence-migration">
      启动迁移快照
    </h2>
    <p>以下是当前服务进程启动时的结果，不是实时数据库检查或整体升级结论。</p>
    <p
      v-if="!online || migrationEvidence.isPaused.value"
      role="status"
    >
      网络已断开，启动迁移快照未确认。
    </p>
    <p
      v-else-if="migrationEvidence.isFetching.value || migrationEvidence.isPending.value"
      role="status"
    >
      正在读取启动迁移快照…
    </p>
    <p
      v-else-if="migrationEvidence.isError.value"
      role="alert"
    >
      未能取得启动迁移快照。
    </p>
    <template v-else-if="migration">
      <p>制品版本：{{ migration.artifactVersion ?? "未提供" }}</p>
      <p :role="migration.passed ? 'status' : 'alert'">
        {{ migration.passed ? "启动迁移检查通过" : "启动迁移检查未通过" }}
      </p>
      <p v-if="migration.passed || migration.applied > 0">
        已应用迁移 {{ migration.applied }} 项
      </p>
    </template>
    <el-button
      v-if="online && !migrationEvidence.isFetching.value && !migrationEvidence.isPending.value"
      text
      data-refresh-migration-evidence
      @click="migrationEvidence.refetch()"
    >
      {{ migrationEvidence.isError.value ? "重试读取启动快照" : "刷新启动快照" }}
    </el-button>
  </section>
</template>
