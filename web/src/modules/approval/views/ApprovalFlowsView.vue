<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from "vue";
import { useQuery, useQueryClient } from "@tanstack/vue-query";
import { ElMessage, ElMessageBox } from "element-plus";
import { errorMessage } from "@/api/problem";
import {
  getFlow,
  listApprovalUserOptions,
  listFlows,
  listStuckTasks,
  publishFlow,
  reassignTask,
  saveFlow,
  simulateFlow,
  type ApprovalFlow,
  type ApprovalFlowDefinition,
} from "@/api/approval";
import { useAuthStore } from "@/app/stores/auth";

const auth = useAuthStore();
const queryClient = useQueryClient();
const selectedFlowCode = ref("");
const activeTab = ref("designer");
const definitionText = ref("");
const applicantUserId = ref("");
const factsText = ref("{}");
const savePending = ref(false);
const simulationPending = ref(false);
const publishPending = ref(false);
const simulation = ref<Awaited<ReturnType<typeof simulateFlow>>>();
const simulationError = ref("");
let simulationGeneration = 0;

const flowsQuery = useQuery({ queryKey: ["approval", "flows"], queryFn: listFlows });
const flows = computed(() => flowsQuery.data.value ?? []);
const flowQuery = useQuery({
  queryKey: computed(() => ["approval", "flow", selectedFlowCode.value]),
  queryFn: () => getFlow(selectedFlowCode.value),
  enabled: computed(() => selectedFlowCode.value.length > 0),
});
const userOptionsQuery = useQuery({
  queryKey: ["approval", "user-options"],
  queryFn: listApprovalUserOptions,
  enabled: computed(() => auth.can("sys:flow:view")),
});
const selectedFlow = computed(() => flowQuery.data.value);
const editable = computed(() => auth.can("sys:flow:edit"));
const publishable = computed(() => auth.can("sys:flow:publish"));
const canManageStuck = computed(() => auth.can("sys:flow:edit"));
const stuckQuery = useQuery({
  queryKey: ["approval", "stuck"],
  queryFn: listStuckTasks,
  enabled: canManageStuck,
});

watch(flows, (items) => {
  if (!items.some((item) => item.definition?.flowCode === selectedFlowCode.value)) {
    selectedFlowCode.value = items[0]?.definition?.flowCode ?? "";
  }
}, { immediate: true });

watch(selectedFlow, (flow) => {
  definitionText.value = flow?.definition ? JSON.stringify(flow.definition, null, 2) : "";
  simulation.value = undefined;
});

const savedDefinitionText = computed(() => selectedFlow.value?.definition
  ? JSON.stringify(selectedFlow.value.definition, null, 2) : "");
const definitionDirty = computed(() => definitionText.value !== savedDefinitionText.value);
// 发布请求只携带已保存的版本号，不携带编辑框中的 JSON。
const canPublishSaved = computed(() => {
  const flow = selectedFlow.value;
  return publishable.value && flowQuery.isSuccess.value && !flowQuery.isFetching.value && !flowQuery.isPaused.value
    && flow?.status === "DRAFT" && !!flow.versionId && Number.isSafeInteger(flow.version)
    && flow.definition?.flowCode === selectedFlowCode.value && !definitionDirty.value && !savePending.value;
});
let publishContext = 0;
watch([selectedFlowCode, definitionText, () => auth.user], () => { publishContext++; }, { flush: "sync" });
onBeforeUnmount(() => { publishContext++; });

const canSimulate = computed(() => {
  const flow = selectedFlow.value;
  return editable.value && flowQuery.isSuccess.value && !flowQuery.isFetching.value && !flowQuery.isPaused.value
    && !!flow?.versionId && Number.isSafeInteger(flow.version) && !!flow.definition?.docType
    && flow.definition.flowCode === selectedFlowCode.value && !definitionDirty.value && !savePending.value
    && isUuid(applicantUserId.value) === true;
});
watch([selectedFlowCode, selectedFlow, definitionText, applicantUserId, factsText, () => auth.user], () => {
  simulationGeneration++;
  simulation.value = undefined;
  simulationError.value = "";
}, { deep: true, flush: "sync" });

function sameFlowVersion(a: ApprovalFlow, b: ApprovalFlow): boolean {
  return a.versionId === b.versionId && a.version === b.version && a.status === b.status
    && a.definition?.flowCode === b.definition?.flowCode;
}

const previewNodes = computed(() => {
  try {
    const definition = JSON.parse(definitionText.value) as ApprovalFlowDefinition;
    return definition.nodes ?? [];
  } catch {
    return [];
  }
});

function parseDefinition(): ApprovalFlowDefinition {
  const parsed: unknown = JSON.parse(definitionText.value);
  if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) {
    throw new Error("流程定义必须是 JSON 对象。");
  }
  const definition = parsed as ApprovalFlowDefinition;
  if (!definition.flowCode || definition.flowCode !== selectedFlowCode.value) {
    throw new Error("流程编码必须与当前选中的流程一致。");
  }
  if (!Array.isArray(definition.nodes) || definition.nodes.length === 0) {
    throw new Error("流程至少需要一个审批节点。");
  }
  return definition;
}

async function saveDraft(): Promise<void> {
  if (!editable.value || !selectedFlow.value || savePending.value || publishPending.value) return;
  savePending.value = true;
  try {
    const definition = parseDefinition();
    const flow = selectedFlow.value;
    const expectedVersion = flow.status === "DRAFT" ? flow.version : -1;
    if (expectedVersion === undefined) {
      throw new Error("草稿版本缺失，无法安全保存。");
    }
    await saveFlow(selectedFlowCode.value, { definition, expectedVersion });
    await queryClient.invalidateQueries({ queryKey: ["approval", "flows"] });
    await queryClient.invalidateQueries({ queryKey: ["approval", "flow", selectedFlowCode.value] });
    ElMessage.success("审批流草稿已保存。");
  } catch (error) {
    ElMessage.error(errorMessage(error));
  } finally {
    savePending.value = false;
  }
}

async function publishDraft(): Promise<void> {
  const flow = selectedFlow.value;
  if (publishPending.value || !canPublishSaved.value || !flow?.versionId || flow.version === undefined) return;
  const code = selectedFlowCode.value;
  const context = publishContext;
  publishPending.value = true;
  try {
    const { value } = await ElMessageBox.prompt("填写本次发布说明。", "发布审批流", {
      inputType: "textarea",
      inputValidator: (value) => Boolean(value.trim()) || "发布说明不能为空。",
      confirmButtonText: "发布",
      cancelButtonText: "取消",
    });
    if (publishContext !== context || !canPublishSaved.value || !selectedFlow.value
        || !sameFlowVersion(flow, selectedFlow.value)) return;
    await publishFlow(code, {
      versionId: flow.versionId,
      version: flow.version,
      changeNote: value,
    });
    await queryClient.invalidateQueries({ queryKey: ["approval", "flows"] });
    await queryClient.invalidateQueries({ queryKey: ["approval", "flow", code] });
    ElMessage.success("审批流已发布。");
  } catch (error) {
    if (error === "cancel" || error === "close") return;
    ElMessage.error(errorMessage(error));
  } finally {
    publishPending.value = false;
  }
}

async function runSimulation(): Promise<void> {
  const flow = selectedFlow.value;
  const docType = flow?.definition?.docType;
  if (!canSimulate.value || !flow || !docType || simulationPending.value) return;
  const code = selectedFlowCode.value;
  const input = { docType, applicantUserId: applicantUserId.value, factsText: factsText.value };
  const generation = simulationGeneration;
  const current = () => generation === simulationGeneration && editable.value;
  const changed = "服务器已保存版本发生变化，请重新读取流程后再试算。";
  simulationPending.value = true;
  simulation.value = undefined;
  simulationError.value = "";
  try {
    const facts: unknown = JSON.parse(input.factsText);
    if (!facts || typeof facts !== "object" || Array.isArray(facts)) {
      throw new Error("试算事实必须是 JSON 对象。");
    }
    // 现有接口只接受事实、始终试算服务器当前草稿/发布版；前后核对版本，不声称可锁定版本。
    const before = await getFlow(code);
    if (!current()) return;
    if (!sameFlowVersion(flow, before)) throw new Error(changed);
    const result = await simulateFlow(code, {
      docType: input.docType,
      applicantUserId: input.applicantUserId,
      facts: facts as Record<string, unknown>,
    });
    if (!current()) return;
    const after = await getFlow(code);
    if (!current()) return;
    if (!sameFlowVersion(flow, after) || result.flowCode !== code) throw new Error(changed);
    simulation.value = result;
  } catch (error) {
    if (current()) simulationError.value = errorMessage(error);
  } finally {
    simulationPending.value = false;
  }
}

async function reassign(taskId: string | undefined, version: number | undefined): Promise<void> {
  if (!taskId || version === undefined || !auth.can("sys:flow:admin")) return;
  try {
    const { value: toUserId } = await ElMessageBox.prompt("填写接管人的用户编号。", "管理员改派", {
      inputValidator: isUuid,
      confirmButtonText: "下一步",
      cancelButtonText: "取消",
    });
    const { value: reason } = await ElMessageBox.prompt("填写改派原因。", "管理员改派", {
      inputType: "textarea",
      inputValidator: (value) => Boolean(value.trim()) || "改派原因不能为空。",
      confirmButtonText: "确认改派",
      cancelButtonText: "取消",
    });
    await reassignTask(taskId, { version, toUserId, reason });
    await queryClient.invalidateQueries({ queryKey: ["approval", "stuck"] });
    await queryClient.invalidateQueries({ queryKey: ["approval", "todo"] });
    ElMessage.success("审批任务已改派。");
  } catch (error) {
    if (error === "cancel" || error === "close") return;
    ElMessage.error(errorMessage(error));
  }
}

function isUuid(value: string): boolean | string {
  return /^[0-9a-f]{8}-[0-9a-f]{4}-[1-8][0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i.test(value)
    || "请输入有效的用户编号。";
}

function formatDate(value: string | undefined): string {
  return value ? new Date(value).toLocaleString("zh-CN", { hour12: false }) : "—";
}
</script>

<template>
  <section>
    <header class="page-header">
      <div>
        <p class="eyebrow">
          APPROVAL · FLOW DESIGN
        </p>
        <h1 class="page-heading">
          审批流管理
        </h1>
        <p class="page-note">
          编辑规范流程定义，试算审批路径，并查看异常待办。
        </p>
      </div>
    </header>

    <el-tabs
      v-model="activeTab"
      class="panel flow-panel"
    >
      <el-tab-pane
        label="流程设计与试算"
        name="designer"
      >
        <div class="flow-layout">
          <aside class="flow-list">
            <p class="section-label">
              已登记流程
            </p>
            <el-button
              v-for="flow in flows"
              :key="flow.flowId"
              class="flow-choice"
              :type="flow.definition?.flowCode === selectedFlowCode ? 'primary' : 'default'"
              plain
              @click="selectedFlowCode = flow.definition?.flowCode ?? ''"
            >
              <span>{{ flow.definition?.name ?? flow.definition?.flowCode }}</span>
              <small>{{ flow.status }} · V{{ flow.versionNo }}</small>
            </el-button>
            <el-empty
              v-if="!flowsQuery.isLoading.value && flows.length === 0"
              description="暂无流程"
            />
          </aside>

          <div
            v-if="selectedFlow"
            class="flow-editor"
          >
            <div class="editor-heading">
              <div>
                <h2>{{ selectedFlow.definition?.name }}</h2>
                <span class="font-mono">{{ selectedFlow.definition?.flowCode }} · V{{ selectedFlow.versionNo }}</span>
              </div>
              <div class="editor-actions">
                <el-button
                  type="primary"
                  :disabled="!editable || publishPending"
                  :loading="savePending"
                  @click="saveDraft"
                >
                  保存草稿
                </el-button>
                <el-button
                  :disabled="!canPublishSaved || publishPending"
                  @click="publishDraft"
                >
                  发布版本
                </el-button>
              </div>
            </div>

            <el-alert
              v-if="definitionDirty && publishable && selectedFlow.status === 'DRAFT'"
              title="流程定义尚未保存。请先保存草稿，再发布。"
              type="info"
              :closable="false"
            />
            <el-alert
              v-if="selectedFlow.status !== 'DRAFT'"
              title="当前显示已发布版本。保存时会创建新的流程草稿。"
              type="info"
              :closable="false"
            />

            <div class="designer-grid">
              <div class="node-preview">
                <p class="section-label">
                  节点顺序
                </p>
                <ol>
                  <li
                    v-for="node in previewNodes"
                    :key="node.nodeCode"
                  >
                    <strong>{{ node.nodeName || node.nodeCode }}</strong>
                    <span class="font-mono">{{ node.nodeCode }}</span>
                  </li>
                </ol>
                <el-empty
                  v-if="previewNodes.length === 0"
                  description="JSON 尚未形成有效节点列表"
                />
              </div>
              <el-form
                label-position="top"
                class="json-editor"
              >
                <el-form-item label="规范流程定义 JSON">
                  <el-input
                    v-model="definitionText"
                    type="textarea"
                    :rows="20"
                    :readonly="!editable"
                    spellcheck="false"
                  />
                </el-form-item>
              </el-form>
            </div>

            <section
              class="user-options-panel"
              aria-label="活动账号参照"
            >
              <div>
                <p class="section-label">
                  活动账号参照
                </p>
                <p class="page-note">
                  配置 USERS 策略时可核对账号编号与展示名。
                </p>
              </div>
              <el-table
                :data="userOptionsQuery.data.value ?? []"
                size="small"
                row-key="id"
                max-height="240"
              >
                <el-table-column
                  prop="displayName"
                  label="姓名"
                  min-width="140"
                />
                <el-table-column
                  prop="username"
                  label="账号"
                  min-width="150"
                />
                <el-table-column
                  prop="id"
                  label="用户编号"
                  min-width="300"
                />
              </el-table>
              <el-empty
                v-if="!userOptionsQuery.isLoading.value && (userOptionsQuery.data.value?.length ?? 0) === 0"
                description="暂无可选活动账号"
              />
            </section>

            <div class="simulation-panel">
              <div>
                <p class="section-label">
                  流程试算
                </p>
                <p class="page-note">
                  只试算服务器已保存的流程定义。输入当前单据类型登记的事实，未保存的编辑不参与。
                </p>
              </div>
              <el-form
                class="simulation-form"
                label-position="top"
              >
                <el-form-item label="申请人用户编号">
                  <el-input
                    v-model="applicantUserId"
                    placeholder="UUID"
                  />
                </el-form-item>
                <el-form-item label="单据事实 JSON">
                  <el-input
                    v-model="factsText"
                    type="textarea"
                    :rows="5"
                    spellcheck="false"
                  />
                </el-form-item>
                <el-button
                  type="primary"
                  :disabled="!canSimulate"
                  :loading="simulationPending"
                  @click="runSimulation"
                >
                  试算
                </el-button>
              </el-form>
              <p
                v-if="definitionDirty"
                role="status"
              >
                流程定义尚未保存。请先保存，再试算。
              </p>
              <el-alert
                v-if="simulationError"
                :title="simulationError"
                type="error"
                :closable="false"
              >
                <el-button
                  link
                  :disabled="definitionDirty || flowQuery.isFetching.value"
                  @click="flowQuery.refetch()"
                >
                  重新读取流程
                </el-button>
              </el-alert>
              <p
                v-if="simulation"
                role="status"
              >
                按已保存版本 V{{ selectedFlow.versionNo }} 试算。
              </p>
              <el-table
                v-if="simulation"
                :data="simulation.nodes"
                size="small"
                row-key="nodeCode"
              >
                <el-table-column
                  prop="nodeName"
                  label="节点"
                  min-width="150"
                />
                <el-table-column
                  label="解析审批人"
                  min-width="260"
                >
                  <template #default="scope">
                    <span
                      v-for="approver in scope.row.approvers"
                      :key="approver.id"
                      class="approver-chip"
                    >
                      {{ approver.displayName || approver.username || approver.id }}
                    </span>
                    <span v-if="scope.row.approvers.length === 0">未解析到人员</span>
                  </template>
                </el-table-column>
                <el-table-column
                  prop="nextNodeCode"
                  label="下一节点"
                  width="150"
                />
                <el-table-column
                  label="解析说明"
                  width="180"
                >
                  <template #default="scope">
                    <span v-if="scope.row.administratorFallbackUsed">管理员接管</span>
                    <span v-else-if="scope.row.nodeFallbackUsed">使用节点后备策略</span>
                    <span v-else>使用节点审批人策略</span>
                  </template>
                </el-table-column>
              </el-table>
            </div>
          </div>
          <el-skeleton
            v-else-if="flowQuery.isLoading.value"
            :rows="8"
            animated
          />
          <el-empty
            v-else
            description="选择一个审批流"
          />
        </div>
      </el-tab-pane>

      <el-tab-pane
        v-if="canManageStuck"
        label="异常待办"
        name="stuck"
      >
        <el-table
          v-loading="stuckQuery.isLoading.value"
          :data="stuckQuery.data.value ?? []"
          row-key="taskId"
        >
          <el-table-column
            prop="docTitle"
            label="单据标题"
            min-width="220"
          />
          <el-table-column
            prop="nodeName"
            label="审批节点"
            width="160"
          />
          <el-table-column
            prop="reason"
            label="异常原因"
            min-width="180"
          />
          <el-table-column
            label="时限"
            width="190"
          >
            <template #default="scope">
              {{ formatDate(scope.row.dueAt) }}
            </template>
          </el-table-column>
          <el-table-column
            label="操作"
            width="110"
            fixed="right"
          >
            <template #default="scope">
              <el-button
                v-if="auth.can('sys:flow:admin')"
                link
                type="primary"
                @click="reassign(scope.row.taskId, scope.row.version)"
              >
                管理员改派
              </el-button>
            </template>
          </el-table-column>
        </el-table>
        <el-empty
          v-if="!stuckQuery.isLoading.value && (stuckQuery.data.value?.length ?? 0) === 0"
          description="暂无异常待办"
        />
      </el-tab-pane>
    </el-tabs>
  </section>
</template>

<style scoped>
.page-header {
  margin-bottom: 20px;
}

.eyebrow,
.section-label {
  margin: 0 0 8px;
  color: var(--c-text-2);
  font-family: var(--font-mono);
  font-size: 11px;
}

.flow-panel {
  padding: 8px 14px 16px;
}

.flow-layout {
  display: grid;
  grid-template-columns: minmax(200px, 250px) minmax(0, 1fr);
  gap: 22px;
  min-height: 560px;
}

.flow-list {
  padding-right: 16px;
  border-right: 1px solid var(--c-border);
}

.flow-choice {
  display: flex;
  width: 100%;
  height: auto;
  min-height: 54px;
  margin: 0 0 8px;
  padding: 9px 12px;
  align-items: flex-start;
  flex-direction: column;
  white-space: normal;
}

.flow-choice small {
  margin-top: 5px;
  color: var(--c-text-2);
  font-family: var(--font-mono);
}

.flow-editor {
  min-width: 0;
}

.editor-heading {
  display: flex;
  margin-bottom: 14px;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
}

.editor-heading h2 {
  margin: 0 0 6px;
  font-size: 17px;
}

.editor-heading .font-mono {
  color: var(--c-text-2);
  font-size: 12px;
}

.editor-actions {
  display: flex;
  gap: 8px;
}

.designer-grid {
  display: grid;
  margin-top: 18px;
  grid-template-columns: minmax(190px, 240px) minmax(0, 1fr);
  gap: 18px;
}

.node-preview {
  padding: 12px;
  border: 1px solid var(--c-border);
}

.node-preview ol {
  margin: 0;
  padding: 0;
  list-style: none;
}

.node-preview li {
  display: flex;
  margin-bottom: 8px;
  padding: 10px;
  flex-direction: column;
  gap: 5px;
  border-left: 3px solid var(--c-border-strong);
  background: var(--c-surface-2);
}

.node-preview li span {
  color: var(--c-text-2);
  font-size: 11px;
}

.json-editor {
  min-width: 0;
}

.json-editor :deep(textarea),
.simulation-form :deep(textarea) {
  font-family: var(--font-mono);
  font-size: 12px;
}

.simulation-panel {
  display: grid;
  margin-top: 18px;
  padding-top: 16px;
  border-top: 1px solid var(--c-border);
  grid-template-columns: minmax(180px, 240px) minmax(240px, 340px) minmax(0, 1fr);
  gap: 16px;
  align-items: start;
}

.user-options-panel {
  margin-top: 18px;
  padding-top: 16px;
  border-top: 1px solid var(--c-border);
}

.approver-chip {
  display: inline-block;
  margin: 2px 8px 2px 0;
}

@media (max-width: 1000px) {
  .flow-layout,
  .designer-grid,
  .simulation-panel {
    grid-template-columns: 1fr;
  }

  .flow-list {
    padding-right: 0;
    border-right: 0;
    border-bottom: 1px solid var(--c-border);
    padding-bottom: 12px;
  }
}
</style>
