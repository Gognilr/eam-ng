<script setup lang="ts">
import { computed, ref, watch, onBeforeUnmount } from "vue";
import { feedbackContext, clearFeedbackContext } from "../feedback-context";
import { useQuery, useQueryClient } from "@tanstack/vue-query";
import { useRoute } from "vue-router";
import { useAuthStore } from "@/app/stores/auth";
import {
  opsHealth,
  opsBackups,
  opsJobs,
  opsReleases,
  opsUsage,
  runOpsJob,
  feedbackList,
  submitFeedback,
  handleFeedback,
} from "@/api/ops";
import { uploadFile, downloadFile } from "@/api/client";
import { recentActions } from "@/api/recent-actions";
import type { components } from "@/api/generated/schema";
import { errorMessage } from "@/api/problem";
const auth = useAuthStore();
const route = useRoute();
const cache = useQueryClient();
const tab = ref("feedback");
const error = ref("");
const busy = ref(false);
const description = ref("");
const screenshot = ref<File | undefined>(feedbackContext.value?.screenshot);
watch(feedbackContext, (context) => {
  screenshot.value = context?.screenshot;
});
const screenshotUrl = ref("");
watch(
  screenshot,
  (file) => {
    if (screenshotUrl.value) URL.revokeObjectURL(screenshotUrl.value);
    screenshotUrl.value = file ? URL.createObjectURL(file) : "";
  },
  { immediate: true },
);
onBeforeUnmount(() => {
  if (screenshotUrl.value) URL.revokeObjectURL(screenshotUrl.value);
});
const submitted = ref("");
const permissions = computed(() => auth.user?.permissions ?? []);
const allowed = (permission: string) => permissions.value.includes(permission);
const enabled = (name: string, permission: string) =>
  computed(() => tab.value === name && allowed(permission));
const health = useQuery({
  queryKey: ["ops", "health"],
  queryFn: opsHealth,
  enabled: enabled("health", "ops:health:view"),
  refetchInterval: 30000,
});
const backups = useQuery({
  queryKey: ["ops", "backups"],
  queryFn: opsBackups,
  enabled: enabled("backups", "ops:backup:view"),
  refetchInterval: 30000,
});
const jobs = useQuery({
  queryKey: ["ops", "jobs"],
  queryFn: opsJobs,
  enabled: enabled("jobs", "ops:job:view"),
});
const releases = useQuery({
  queryKey: ["ops", "releases"],
  queryFn: opsReleases,
  enabled: enabled("releases", "ops:health:view"),
});
const feedback = useQuery({
  queryKey: ["ops", "feedback"],
  queryFn: feedbackList,
  enabled: enabled("feedback", "ops:feedback:handle"),
});
const period = ref<string[]>([]);
const interval = ref({ from: "", to: "" });
const usage = useQuery({
  queryKey: computed(() => ["ops", "usage", interval.value]),
  queryFn: () => opsUsage(interval.value.from, interval.value.to),
  enabled: computed(
    () =>
      tab.value === "usage" &&
      allowed("ops:usage:view") &&
      Boolean(interval.value.from && interval.value.to),
  ),
});
const queryError = computed(
  () =>
    ({
      health: health.error.value,
      backups: backups.error.value,
      jobs: jobs.error.value,
      releases: releases.error.value,
      feedback: feedback.error.value,
      usage: usage.error.value,
    })[tab.value as "health"],
);
const chosen = ref<components["schemas"]["FeedbackView"]>();
const resolution = ref("");
async function execute(action: () => Promise<void>): Promise<void> {
  error.value = "";
  busy.value = true;
  try {
    await action();
  } catch (failure) {
    error.value = errorMessage(failure);
  } finally {
    busy.value = false;
  }
}
function refresh(): void {
  void cache.invalidateQueries({ queryKey: ["ops"] });
}
function fileSelected(event: Event): void {
  screenshot.value = (event.target as HTMLInputElement).files?.[0];
}
function removeScreenshot(): void {
  screenshot.value = undefined;
  if (feedbackContext.value)
    feedbackContext.value = { ...feedbackContext.value, screenshot: undefined };
}
function send(): void {
  void execute(async () => {
    const file = screenshot.value ? await uploadFile(screenshot.value, "PHOTO") : undefined;
    const value = await submitFeedback({
      channel: "WEB",
      route: feedbackContext.value?.route ?? route.path,
      appVersion: feedbackContext.value?.appVersion ?? __APP_VERSION__,
      description: description.value,
      screenshotFileId: file?.id,
      clientLog: [...(feedbackContext.value?.clientLog ?? recentActions())],
    });
    submitted.value = value.id ?? "";
    description.value = "";
    screenshot.value = undefined;
    clearFeedbackContext();
    refresh();
  });
}
function run(code?: string): void {
  if (code)
    void execute(async () => {
      await runOpsJob(code);
      await cache.invalidateQueries({ queryKey: ["ops", "jobs"] });
    });
}
function handle(action?: string): void {
  if (action && chosen.value?.id)
    void execute(async () => {
      chosen.value = await handleFeedback(
        chosen.value!.id!,
        action,
        chosen.value!.version ?? 0,
        resolution.value,
      );
      refresh();
    });
}
function inspect(value: components["schemas"]["FeedbackView"]): void {
  chosen.value = value;
  resolution.value = value.resolution ?? "";
}
function selectPeriod(): void {
  if (period.value?.[0] && period.value?.[1])
    interval.value = {
      from: new Date(`${period.value[0]}T00:00:00`).toISOString(),
      to: new Date(`${period.value[1]}T00:00:00`).toISOString(),
    };
}
function downloadScreenshot(id: string): void {
  void execute(() => downloadFile(`/api/v1/file/files/${id}/content`, "feedback-screenshot"));
}
</script>
<template>
  <section
    class="tool-page"
    data-page-code="ops"
  >
    <header class="tool-heading">
      <h1 class="page-heading">
        运维与反馈
      </h1>
      <el-button
        :disabled="busy"
        @click="refresh"
      >
        刷新
      </el-button>
    </header>
    <el-alert
      v-if="error || queryError"
      type="error"
      :closable="false"
      :title="error || errorMessage(queryError)"
    />
    <el-tabs v-model="tab">
      <el-tab-pane
        v-if="allowed('ops:health:view')"
        label="系统健康"
        name="health"
      >
        <template v-if="health.data.value">
          <dl class="tool-summary">
            <div>
              <dt>服务</dt>
              <dd>{{ health.data.value.status }}</dd>
            </div>
            <div>
              <dt>采样时间</dt>
              <dd>{{ health.data.value.observedAt }}</dd>
            </div>
          </dl>
          <el-table
            :data="
              Object.entries(health.data.value.metrics ?? {}).map(([name, value]) => ({
                name,
                value,
              }))
            "
          >
            <el-table-column
              prop="name"
              label="指标"
            /><el-table-column
              prop="value"
              label="值"
              align="right"
            />
          </el-table>
          <h2>存储卷</h2>
          <el-table :data="health.data.value.storage?.volumes ?? []">
            <el-table-column
              prop="code"
              label="卷"
            /><el-table-column
              prop="status"
              label="状态"
            /><el-table-column
              prop="usedBytes"
              label="已用字节"
              align="right"
            /><el-table-column
              prop="freeBytes"
              label="可用字节"
              align="right"
            /><el-table-column
              prop="estimatedFullAt"
              label="预计用满"
            />
          </el-table>
          <h2>集成</h2>
          <el-table :data="health.data.value.integrations ?? []">
            <el-table-column
              prop="name"
              label="集成"
            /><el-table-column
              prop="status"
              label="状态"
            /><el-table-column
              prop="consecutiveFailures"
              label="连续失败"
              align="right"
            /><el-table-column
              prop="lastSuccessAt"
              label="最近成功"
            />
          </el-table>
          <h2>模块</h2>
          <el-table :data="health.data.value.modules ?? []">
            <el-table-column
              prop="name"
              label="模块"
            /><el-table-column label="状态">
              <template #default="scope">
                {{ scope.row.enabled ? "启用" : "停用" }}
              </template>
            </el-table-column>
          </el-table>
          <h2>终端</h2>
          <el-empty
            v-if="!health.data.value.terminalsAvailable"
            description="终端服务尚不可用"
          />
        </template>
      </el-tab-pane>
      <el-tab-pane
        v-if="allowed('ops:backup:view')"
        label="备份"
        name="backups"
      >
        <template v-if="backups.data.value">
          <el-alert
            v-if="backups.data.value.state?.overdue"
            type="warning"
            :closable="false"
            title="数据库成功备份超过配置时限"
          />
          <dl class="tool-summary">
            <div>
              <dt>最近数据库成功状态</dt>
              <dd>{{ backups.data.value.state?.lastSuccess ?? "未记录成功" }}</dd>
            </div>
            <div>
              <dt>最长间隔（分钟）</dt>
              <dd>{{ backups.data.value.state?.thresholdMinutes }}</dd>
            </div>
          </dl>
          <el-table :data="backups.data.value.runs ?? []">
            <el-table-column
              prop="kind"
              label="类型"
            /><el-table-column
              prop="finishedAt"
              label="完成时间"
            /><el-table-column
              prop="status"
              label="状态"
            /><el-table-column
              prop="sizeBytes"
              label="字节"
              align="right"
            /><el-table-column
              prop="message"
              label="结果摘要"
            />
          </el-table>
        </template>
      </el-tab-pane>
      <el-tab-pane
        v-if="allowed('ops:job:view')"
        label="定时任务"
        name="jobs"
      >
        <el-table :data="jobs.data.value ?? []">
          <el-table-column
            prop="code"
            label="任务"
            min-width="220"
          /><el-table-column
            prop="ownerModule"
            label="模块"
            width="100"
          /><el-table-column label="最近执行">
            <template #default="scope">
              {{ scope.row.recentExecutions?.[0]?.status ?? "—" }} ·
              {{ scope.row.recentExecutions?.[0]?.startedAt ?? "—" }}
            </template>
          </el-table-column><el-table-column
            label="操作"
            width="130"
          >
            <template #default="scope">
              <el-button
                v-if="scope.row.availableActions?.includes('run')"
                :disabled="busy"
                @click="run(scope.row.code)"
              >
                手动执行
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </el-tab-pane>
      <el-tab-pane
        v-if="allowed('ops:health:view')"
        label="版本"
        name="releases"
      >
        <el-table :data="releases.data.value ?? []">
          <el-table-column
            prop="releaseVersion"
            label="发布版本"
          /><el-table-column
            prop="previousVersion"
            label="上次版本"
          /><el-table-column
            prop="buildTime"
            label="构建时间"
          /><el-table-column
            prop="firstStartedAt"
            label="首次启动"
          /><el-table-column
            prop="gitCommit"
            label="提交"
          />
        </el-table>
      </el-tab-pane>
      <el-tab-pane
        v-if="allowed('ops:usage:view')"
        label="使用情况"
        name="usage"
      >
        <div class="tool-toolbar">
          <el-date-picker
            v-model="period"
            type="daterange"
            value-format="YYYY-MM-DD"
            start-placeholder="开始日期（含）"
            end-placeholder="结束日期（不含）"
          /><el-button @click="selectPeriod">
            查询
          </el-button>
        </div>
        <template v-if="usage.data.value">
          <dl class="tool-summary">
            <div>
              <dt>当前有效账号</dt>
              <dd>{{ usage.data.value.login?.activeUsers }}</dd>
            </div>
            <div>
              <dt>窗口内登录账号</dt>
              <dd>{{ usage.data.value.login?.loggedInUsers }}</dd>
            </div>
            <div>
              <dt>登录率</dt>
              <dd>
                {{
                  usage.data.value.login?.loginRate == null
                    ? "—"
                    : `${(usage.data.value.login.loginRate * 100).toFixed(1)}%`
                }}
              </dd>
            </div>
          </dl>
          <el-table :data="usage.data.value.operations ?? []">
            <el-table-column
              prop="moduleCode"
              label="模块"
            /><el-table-column
              prop="action"
              label="已审计操作"
            /><el-table-column
              prop="count"
              label="次数"
              align="right"
            />
          </el-table><el-table :data="usage.data.value.businessMetrics ?? []">
            <el-table-column
              prop="code"
              label="业务指标"
            /><el-table-column label="结果">
              <template #default="scope">
                {{ scope.row.available ? scope.row.value : "提供方不可用" }}
              </template>
            </el-table-column>
          </el-table>
        </template>
      </el-tab-pane>
      <el-tab-pane
        label="问题反馈"
        name="feedback"
      >
        <el-form
          label-position="top"
          class="tool-form"
        >
          <el-form-item label="问题描述">
            <el-input
              v-model="description"
              type="textarea"
              :rows="5"
              :maxlength="10000"
              show-word-limit
            />
          </el-form-item><el-form-item label="截图">
            <img
              v-if="screenshotUrl"
              :src="screenshotUrl"
              alt="待提交的问题截图"
              style="max-width: 100%; max-height: 240px; object-fit: contain"
            >
            <el-button
              v-if="screenshot"
              @click="removeScreenshot"
            >
              移除截图
            </el-button>
            <input
              type="file"
              accept="image/png,image/jpeg,image/webp"
              aria-label="问题截图"
              @change="fileSelected"
            >
          </el-form-item><el-button
            type="primary"
            :loading="busy"
            :disabled="!description.trim()"
            @click="send"
          >
            提交反馈
          </el-button>
        </el-form>
        <p
          v-if="submitted"
          class="font-mono"
        >
          已提交 {{ submitted }}
        </p>
        <template v-if="allowed('ops:feedback:handle')">
          <h2>反馈处理</h2>
          <el-table
            :data="feedback.data.value ?? []"
            @row-click="inspect"
          >
            <el-table-column
              prop="createdAt"
              label="提交时间"
            /><el-table-column
              prop="route"
              label="页面"
            /><el-table-column
              prop="status"
              label="状态"
            /><el-table-column
              prop="description"
              label="描述"
              show-overflow-tooltip
            />
          </el-table>
        </template>
      </el-tab-pane>
    </el-tabs>
    <el-dialog
      :model-value="Boolean(chosen)"
      title="处理反馈"
      width="min(680px, 94vw)"
      @close="chosen = undefined"
    >
      <template v-if="chosen">
        <p class="feedback-description">
          {{ chosen.description }}
        </p>
        <p class="font-mono">
          {{ chosen.channel }} · {{ chosen.route }}
        </p>
        <el-button
          v-if="chosen.screenshotFileId"
          @click="downloadScreenshot(chosen.screenshotFileId)"
        >
          下载截图
        </el-button><el-input
          v-model="resolution"
          type="textarea"
          :rows="4"
          :maxlength="3000"
          show-word-limit
          aria-label="处理结论"
        />
        <div class="tool-toolbar">
          <el-button
            v-for="action in chosen.availableActions"
            :key="action.code"
            :loading="busy"
            @click="handle(action.code)"
          >
            {{ action.label }}
          </el-button>
        </div>
      </template>
    </el-dialog>
  </section>
</template>
<style scoped>
h2 {
  font-size: 18px;
  margin: 24px 0 12px;
}
.feedback-description {
  white-space: pre-wrap;
  overflow-wrap: anywhere;
}
.el-textarea {
  margin: 14px 0;
}
</style>
