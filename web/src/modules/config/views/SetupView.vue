<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from "vue";
import { useRoute, useRouter } from "vue-router";
import { client, requireOk, unwrap } from "@/api/client";
import type { components } from "@/api/generated/schema";
import { errorMessage } from "@/api/problem";
import { localRegisteredRoute } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";

const auth = useAuthStore();
const route = useRoute();
const router = useRouter();
type Data = components["schemas"];
const sections: Record<string, string> = {
  "asset-domains": "资产域", dictionary: "字典", "number-rule": "编号", rule: "规则草稿", approval: "审批草稿",
};
const states = { NEW: "可补充", SAME: "相同", MODIFIED: "已有差异，保留原值" };
const steps = ["组织与岗位", "基础配置", "分类与建档", "规则与审批", "现场核对"];
const step = computed(() => steps[Number(route.query.step)] ? Number(route.query.step) : 0);
const preview = shallowRef<Data["PreviewResult"]>();
const selected = ref<string[]>([]);
const notice = ref("");
const busy = ref(false);
const checks = ref<string[]>([]);
const available = shallowRef<Set<string>>();
let current: AbortController | undefined;
function clear() {
  current?.abort();
  preview.value = undefined;
  checks.value = [];
  available.value = undefined;
  selected.value = [];
  busy.value = false;
  notice.value = "";
}
watch(() => auth.user, clear, { deep: true, flush: "sync" });
onBeforeUnmount(clear);
function go(index: number) {
  if (!busy.value) void router.replace({ query: { step: index } });
}
function key(row: Data["PackageDiffEntry"]) {
  return row.section + ":" + row.code;
}
async function run(work: (signal: AbortSignal) => Promise<void>) {
  if (busy.value || !auth.can("sys:package:import")) return;
  const request = new AbortController();
  current = request;
  busy.value = true;
  notice.value = "";
  try { await work(request.signal); }
  catch (e) {
    if (!request.signal.aborted) notice.value = errorMessage(e) + " 请重新读取配置，核实后再操作。";
  } finally { if (current === request) busy.value = false; }
}
function compare() {
  preview.value = undefined;
  selected.value = [];
  return run(async (signal) => {
    const value = await client.POST("/api/v1/config/packages/asset-defaults/preview", { signal }).then(unwrap);
    if (signal.aborted) return;
    if (!value.id || !value.diff?.length || value.sourceEnv !== "ASSET_SEED") throw new Error("缺少默认配置或版本");
    preview.value = value;
    selected.value = value.diff.filter(r => r.changeType === "NEW").map(key);
  });
}
function apply() {
  const id = preview.value?.id;
  if (!id || busy.value) return;
  const selectedItems: Record<string, string[]> = {};
  for (const item of preview.value?.diff ?? []) {
    if (item.changeType === "NEW" && item.section && item.code && selected.value.includes(key(item))) {
      (selectedItems[item.section] ??= []).push(item.code);
    }
  }
  if (!Object.keys(selectedItems).length) return;
  preview.value = undefined;
  return run(async signal => {
    await client.POST("/api/v1/config/packages/{id}/actions/apply", {
      params: { path: { id } }, body: { selectedItems }, signal,
    }).then(requireOk);
    if (!signal.aborted) notice.value = "已补充所选项。规则和审批仍为草稿，请重新预览并核实发布条件。";
  });
}
function inspectImports() {
  available.value = undefined;
  return run(async signal => {
    const definitions = await client.GET("/api/v1/imports/defs", { signal, cache: "no-store" }).then(unwrap);
    if (!signal.aborted) available.value = new Set(definitions.flatMap(d => d.code ? [d.code] : []));
  });
}
function inspect() {
  checks.value = [];
  return run(async signal => {
    const rows: string[] = [];
    if (auth.can("sys:rule:view")) {
      try {
        const policy = await client.GET("/api/v1/rule/sets/{typeCode}", {
          params: { path: { typeCode: "ASSET_CHANGE_FLOW" } }, signal, cache: "no-store",
        }).then(unwrap);
        rows.push(policy.currentVersionId ? "变动规则有已发布版本，仍须核对匹配结果" : "变动规则尚无已发布版本");
      } catch { rows.push("无法读取变动规则，请核对配置与权限"); }
    } else rows.push("缺少规则查看权限");
    if (auth.can("sys:flow:view")) {
      try {
        const flows = await client.GET("/api/v1/approval/flows", { signal, cache: "no-store" }).then(unwrap);
        for (const [code, label] of [["ASSET_MASTER_CONFIRM", "主档确认"], ["ASSET_CHANGE_STD", "设备变动"], ["ASSET_SCRAP", "报废"]]) {
          const match = flows.filter(flow => flow.definition?.flowCode === code);
          rows.push(label + (match.length ? " · " + match.map(r => "第 " + r.versionNo + " 版 " +
            (r.status === "PUBLISHED" ? "已发布" : "待核对")).join("、") : " · 未查到可见配置"));
        }
      } catch { rows.push("未能读取审批流，请核对权限与服务"); }
    } else rows.push("缺少审批流查看权限");
    if (!signal.aborted) checks.value = rows;
  });
}
const stages = [
  ["T04_LOCATION", "位置和属地"], ["T05_MANUFACTURER", "制造商"], ["T06_MODEL", "型号"],
  ["T07_EQUIPMENT", "设备"], ["T08_MACHINE_RELATION", "机组关系"],
  ["T09_SPECIAL_REGISTRATION", "特种登记"], ["T10_PIPELINE", "压力管道"],
  ["T12_CRITICALITY", "关键性"], ["T13_BOM", "配件关联"],
] as const;
</script>
<template>
  <section class="setup">
    <h1>新厂初始化</h1>
    <p>按现有权限逐步建库。离开后可从当前步骤继续，未提交的选择需重新预览。</p>
    <nav aria-label="建库步骤">
      <button
        v-for="(name, i) in steps"
        :key="name"
        :disabled="busy"
        :aria-current="i === step ? 'step' : undefined"
        @click="go(i)"
      >
        {{ i + 1 }}　{{ name }}
      </button>
    </nav>
    <h2>{{ steps[step] }}</h2>
    <template v-if="step === 0">
      <p>先核对企业根组织、单位简称、编码、属地、岗位与任职。按企业确认结果分配职责，逐岗核实角色与数据范围。</p>
      <router-link
        v-if="localRegisteredRoute('/imports')"
        to="/imports"
      >
        查看已授权的组织和人员模板
      </router-link>
      <p v-else>
        当前账号无导入功能入口，请由有权人员准备基础资料。
      </p>
    </template>
    <template v-if="step === 1">
      <el-button
        :disabled="busy"
        @click="compare"
      >
        读取本机版本和差异
      </el-button>
      <template v-if="preview">
        <p>配置包 {{ preview.systemVersion }}　只补新增项，保留企业已有值。</p>
        <table>
          <thead><tr><th>选择</th><th>内容</th><th>编码</th><th>名称</th><th>差异</th></tr></thead>
          <tbody>
            <tr
              v-for="row in preview.diff"
              :key="key(row)"
            >
              <td>
                <input
                  v-model="selected"
                  type="checkbox"
                  :disabled="busy || row.changeType !== 'NEW'"
                  :value="key(row)"
                  :aria-label="row.name"
                >
              </td>
              <td>{{ sections[row.section ?? ''] }}</td><td>{{ row.code }}</td><td>{{ row.name }}</td>
              <td>{{ row.changeType && states[row.changeType] }}</td>
            </tr>
          </tbody>
        </table>
        <el-button
          type="primary"
          :disabled="busy || !selected.length"
          @click="apply"
        >
          确认导入 {{ selected.length }} 项
        </el-button>
      </template>
    </template>
    <template v-if="step === 2">
      <router-link
        v-if="localRegisteredRoute('/asset/classes')"
        to="/asset/classes"
      >
        维护分类、核对模板版本和型号
      </router-link>
      <p>先按模板下载原表。建库批次用于首次映射，调拨或换装请另办变动申请。</p>
      <div v-if="localRegisteredRoute('/imports')">
        <el-button
          :disabled="busy"
          @click="inspectImports"
        >
          查当前账号可用模板
        </el-button>
        <ul>
          <li
            v-for="[code, name] in stages"
            :key="code"
          >
            <router-link
              v-if="available?.has(code)"
              :to="{ path: '/imports', query: { definition: code } }"
            >
              {{ code.slice(0, 3) }}　{{ name }}
            </router-link>
            <span v-else>{{ code.slice(0, 3) }}　{{ name }} · {{ available ? '未授权或尚未配置' : '待查询' }}</span>
          </li>
        </ul>
        <p>首建后请保留原批次与结果文件。补登记、评估和配件前先核对原安装与最新版本。</p>
        <router-link
          v-if="localRegisteredRoute('/asset/quality')"
          to="/asset/quality"
        >
          查建库缺项
        </router-link>
      </div>
      <p v-else>
        导入功能未授权，请核对岗位权限。
      </p>
    </template>
    <template v-if="step === 3">
      <el-button
        :disabled="busy"
        @click="inspect"
      >
        检查当前配置
      </el-button>
      <p
        v-for="line in checks"
        :key="line"
      >
        {{ line }}
      </p>
      <router-link
        v-if="localRegisteredRoute('/rule/sets')"
        to="/rule/sets"
      >
        核对规则版本
      </router-link>
      <router-link
        v-if="localRegisteredRoute('/approval/flows')"
        to="/approval/flows"
      >
        试算审批人
      </router-link>
      <p>请确认实际岗位、逐节点试算和发布结果。缺少主档确认流程或人员时，首建与重要修改不能办理。</p>
    </template>
    <template v-if="step === 4">
      <p>用授权现场终端逐台核对。先回查实物和安装履历，再按装置检查差异与缺项。</p>
      <router-link
        v-for="target in ['/asset/equipments','/asset/verify-records','/asset/quality'].filter(path => localRegisteredRoute(path))"
        :key="target"
        :to="target"
      >
        {{ target.endsWith('quality') ? '主数据完整度' : target.endsWith('records') ? '专业复核' : '查询台账' }}
      </router-link>
      <p>签名策略、集成开关、备份恢复、证书、管理员和审计员须另行核定。此页不执行发布或投产签收。</p>
    </template>
    <p
      v-if="notice"
      role="status"
    >
      {{ notice }}
    </p>
    <footer>
      <el-button
        v-if="step > 0"
        :disabled="busy"
        @click="go(step - 1)"
      >
        上一步
      </el-button>
      <el-button
        v-if="step + 1 < steps.length"
        :disabled="busy"
        @click="go(step + 1)"
      >
        下一步
      </el-button>
    </footer>
  </section>
</template>
<style scoped>
.setup { max-width: 1080px; padding: 20px; color: var(--c-text); }
nav { display: flex; flex-wrap: wrap; border-bottom: 1px solid var(--c-line-strong); }
nav button { padding: 12px 18px; background: transparent; color: inherit; border: 0; cursor: pointer; }
nav [aria-current] { font-weight: 700; border-bottom: 3px solid currentColor; }
table { margin: 18px 0; border-collapse: collapse; width: 100%; }
td, th { padding: 8px; text-align: left; border-bottom: 1px solid var(--c-line); }
footer { margin-top: 24px; }
li { margin: 10px 0; }
a { margin-right: 20px; }
</style>
