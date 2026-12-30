<script setup lang="ts">
import { ref, watch } from "vue";
import { client, unwrap } from "@/api/client";
import { useInspectionRead, useInspectionWrite } from "../inspection/requests";
import type { Schema } from "./desk";

const specialty = ref("");
const group = ref("");
const leaf = ref("");
const code = ref("");
const sort = ref(0);
const saving = useInspectionWrite();
const tree = (parentId: string, signal: AbortSignal) =>
  client.GET("/api/v1/asset/classes/tree", { signal, params: { query: { parentId: parentId || undefined } } }).then(unwrap);
const roots = useInspectionRead(() => "", tree);
const groups = useInspectionRead(() => specialty.value || undefined, tree);
const leaves = useInspectionRead(() => group.value || undefined, tree);
const { data, failure, refresh } = useInspectionRead(() => leaf.value || undefined, (classId, signal) =>
  client.GET("/api/v1/maint/class-phenomena", { signal, params: { query: { classId } } }).then(unwrap));
watch(specialty, () => { group.value = ""; });
watch(group, () => { leaf.value = ""; });
watch(leaf, () => { saving.reset(); code.value = ""; });
function save(row?: Schema["FailureSetting"], toggle = false) {
  const id = row?.id;
  if (!leaf.value || (row && (!id || !row.code || row.version == null))) return;
  const body: Schema["FailureChange"] = {
    classId: leaf.value, code: row?.code ?? code.value, sort: row?.sort ?? sort.value,
    enabled: row ? toggle ? !row.enabled : !!row.enabled : true, version: row?.version,
  };
  if (!body.code || !Number.isInteger(body.sort)) return;
  void saving.submit({ id, body }, (_, signal) => id
    ? client.PUT("/api/v1/maint/class-phenomena/{id}", { body, signal, params: { path: { id } } }).then(unwrap)
    : client.POST("/api/v1/maint/class-phenomena", { body, signal }).then(unwrap), () => {
    code.value = "";
    refresh();
  });
}
</script>
<template>
  <section class="inspection-panel">
    <h1>子类常见现象</h1>
    <p>从设备分类选择子类。报修选项按使用次数排序，次数相同时按人工顺序排列。</p>
    <fieldset
      :disabled="saving.busy.value"
      class="inspection-line"
    >
      <label>专业 <select v-model="specialty"><option value="">请选择</option>
        <option
          v-for="r in roots.data.value"
          :key="r.id"
          :value="r.id"
          :disabled="!r.enabled"
        >{{ r.name }}</option>
      </select></label>
      <label>大类 <select v-model="group"><option value="">请选择</option>
        <option
          v-for="r in groups.data.value"
          :key="r.id"
          :value="r.id"
          :disabled="!r.enabled"
        >{{ r.name }}</option>
      </select></label>
      <label>子类 <select v-model="leaf"><option value="">请选择</option>
        <option
          v-for="r in leaves.data.value"
          :key="r.id"
          :value="r.id"
          :disabled="!r.enabled"
        >{{ r.name }}</option>
      </select></label>
      <button
        v-if="leaf"
        @click="saving.reset(); refresh()"
      >
        重读配置
      </button>
    </fieldset>
    <p role="alert">
      {{ roots.failure.value || groups.failure.value || leaves.failure.value || failure || saving.failure.value }}
    </p>
    <fieldset
      v-if="data"
      :disabled="saving.busy.value || saving.conflict.value"
    >
      <legend>现象选项</legend>
      <form
        class="inspection-line"
        @submit.prevent="save()"
      >
        <label>新增现象 <select
          v-model="code"
          required
        ><option value="">选择可用字典项</option>
          <option
            v-for="r in data.remaining"
            :key="r.code"
            :value="r.code"
          >{{ r.name }}</option>
        </select></label>
        <label>顺序 <input
          v-model.number="sort"
          type="number"
          required
        ></label>
        <button class="inspection-primary">
          添加
        </button>
      </form>
      <div class="scroll">
        <table>
          <thead><tr><th>名称</th><th>使用次数</th><th>顺序</th><th>状态</th><th>操作</th></tr></thead>
          <tbody>
            <tr
              v-for="r in data.settings"
              :key="r.id"
            >
              <td>{{ r.name }}</td><td>{{ r.uses }}</td>
              <td>
                <input
                  v-model.number="r.sort"
                  type="number"
                  :aria-label="r.name + '顺序'"
                >
              </td>
              <td>{{ !r.valid ? "字典不可用" : r.enabled ? "启用" : "停用" }}</td>
              <td>
                <button
                  :disabled="!r.valid"
                  @click="save(r)"
                >
                  保存顺序
                </button>
                <button
                  :disabled="!r.valid && !r.enabled"
                  @click="save(r,true)"
                >
                  {{ r.enabled ? "停用" : "启用" }}
                </button>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <h2>子类部位</h2>
      <p
        v-for="r in data.parts"
        :key="r.code"
      >
        {{ r.parent }} · {{ r.name }} · 已选 {{ r.uses }} 次
      </p>
      <p v-if="!data.parts?.length">
        未配置可用部位。设备 BOM 在原工单按实物查询。
      </p>
    </fieldset>
  </section>
</template>
