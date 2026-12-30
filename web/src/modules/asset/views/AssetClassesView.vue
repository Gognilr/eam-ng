<script setup lang="ts">
import { computed, onBeforeUnmount, ref, shallowRef, watch } from "vue";
import { useQueryClient } from "@tanstack/vue-query";
import { client, unwrap } from "@/api/client";
import { listDictionaries, listAttrTemplates } from "@/api/attr";
import type { components } from "@/api/generated/schema";
import { errorMessage } from "@/api/problem";
const modelClassLevel = 3;
const listPageSize = 20;
import { localRegisteredRoute } from "@/app/router";
import { useAuthStore } from "@/app/stores/auth";
import LedgerTree from "../components/LedgerTree.vue";

type S = components["schemas"];
const auth = useAuthStore();
const cache = useQueryClient();
const selected = ref<string>();
const row = shallowRef<S["ClassificationRef"]>();
const draft = ref<S["ClassificationRef"]>({});
const dictionaries = shallowRef<S["DictionaryTypeView"][]>([]);
const templates = shallowRef<S["AttrTemplateSummary"][]>([]);
const models = shallowRef<S["PageResultModelView"]>();
const parts = shallowRef<S["BomRef"][]>([]);
const partPage = ref(1);
const partTotal = ref(0);
const pickedModel = shallowRef<S["ModelView"]>();
const modelNumber = ref("");
const source = ref("");
const reason = ref("");
const child = ref("");
const domain = ref("");
const specialty = ref("");
const notice = ref("");
const busy = ref(false);
let request: AbortController | undefined;
const available = computed(() => row.value?.availableActions?.map(a => a.code) ?? []);
const bound = computed(() => templates.value.find(t => t.targetKind === "EQUIP_CLASS" && t.targetRef === row.value?.id));
const published = computed(() => templates.value.filter(t => t.targetKind === "EQUIP_CLASS" && t.enabled && t.currentVersionId));
function items(code: string) {
  return dictionaries.value.find(x => x.code === code)?.items?.filter(i => i.enabled && !i.parentCode) ?? [];
}
function clear() {
  request?.abort();
  row.value = undefined;
  draft.value = {};
  domain.value = specialty.value = "";
  source.value = reason.value = child.value = modelNumber.value = "";
  templates.value = [];
  models.value = undefined;
  parts.value = [];
  dictionaries.value = [];
  busy.value = false;
  notice.value = "";
}
watch(() => auth.user, () => { clear(); selected.value = undefined; }, { deep: true });
onBeforeUnmount(clear);
async function run(task: (signal: AbortSignal) => Promise<void>) {
  if (busy.value || !auth.can("asset:class:view")) return;
  const controller = new AbortController();
  request = controller;
  busy.value = true;
  notice.value = "";
  try { await task(controller.signal); }
  catch (e) { if (!controller.signal.aborted) notice.value = errorMessage(e) + " 请重新读取当前版本。"; }
  finally { if (request === controller) busy.value = false; }
}
async function readModels(id: string, page: number, signal: AbortSignal) {
  const data = await client.GET("/api/v1/asset/models", {
    params: { query: { classId: id, page, size: listPageSize } }, signal, cache: "no-store",
  }).then(unwrap);
  if (data.page !== page || data.items?.some(m => m.classId !== id)) throw new Error("型号与所选分类不符");
  if (!signal.aborted) models.value = data;
}
async function load(id: string | undefined, signal: AbortSignal) {
  const data = id ? await client.GET("/api/v1/asset/classes/{id}", {
    params: { path: { id } }, signal, cache: "no-store",
  }).then(unwrap) : undefined;
  if (signal.aborted) return;
  if (id && data?.id !== id) throw new Error("未能核对分类");
  row.value = data;
  draft.value = { ...data };
  models.value = undefined;
  parts.value = [];
  reason.value = source.value = child.value = modelNumber.value = "";
  const dicts = await listDictionaries();
  if (signal.aborted) return;
  dictionaries.value = dicts;
  if (id && data?.level === modelClassLevel) {
    if (auth.can("sys:attr:view")) {
      const summaries = await listAttrTemplates();
      if (signal.aborted) return;
      templates.value = summaries;
    }
    if (auth.can("asset:model:edit")) await readModels(id, 1, signal);
  }
}
function select(id?: string) {
  if (busy.value) return;
  clear();
  selected.value = id;
  void run(signal => load(id, signal));
}
function save(action: "create" | "edit" | "enable" | "disable" | "bind-template") {
  const current = row.value;
  const id = current?.id;
  const version = current?.version;
  if (!auth.can("asset:class:edit") || (action !== "create" && !available.value.includes(action))) return;
  void run(async signal => {
    let next = id;
    if (action === "create") {
      if (selected.value && !id) throw new Error("请重新选择上级分类");
      const created = await client.POST("/api/v1/asset/classes", {
        body: { name: child.value.trim(), sort: 0, parentId: id,
          ...(!id ? { domainCode: domain.value, specialtyCode: specialty.value } : {}) }, signal,
      }).then(unwrap);
      next = created.id;
    } else {
      if (!id || version == null) throw new Error("缺少分类版本");
      const params = { path: { id } };
      if (action === "edit") {
        const form = draft.value;
        if (!form.name || form.sort == null) throw new Error("请填写名称和排序");
        await client.PUT("/api/v1/asset/classes/{id}", { params, signal,
          body: { version, name: form.name, sort: form.sort, ...(current?.level === modelClassLevel ? {
            tagPrefix: form.tagPrefix || null, forceCriticality: form.forceCriticality || null,
            defaultSeKind: form.defaultSeKind || null,
          } : {}) },
        }).then(unwrap);
      } else if (action === "bind-template") {
        const from = published.value.find(t => t.id === source.value);
        if (!from?.id || from.version == null) throw new Error("请选择已发布源模板");
        await client.POST("/api/v1/asset/classes/{id}/actions/bind-template", {
          params, signal, body: { version, sourceTemplateId: from.id, sourceVersion: from.version, reason: reason.value.trim() },
        }).then(unwrap);
      } else {
        const options = { params, signal, body: { version, reason: reason.value.trim() } };
        if (action === "enable") await client.POST("/api/v1/asset/classes/{id}/actions/enable", options).then(unwrap);
        else await client.POST("/api/v1/asset/classes/{id}/actions/disable", options).then(unwrap);
      }
    }
    if (signal.aborted || !next) return;
    selected.value = next;
    void cache.invalidateQueries({ queryKey: ["asset"] });
    await load(next, signal);
    if (!signal.aborted) notice.value = "已保存并重新读取分类。";
  });
}
function modelPage(page: number) {
  const id = row.value?.id;
  if (!id) return;
  modelNumber.value = "";
  parts.value = [];
  void run(signal => readModels(id, page, signal));
}
function modelBom(model: S["ModelView"], page = 1) {
  const id = model.id;
  if (!id || !auth.can("asset:bom:edit")) return;
  modelNumber.value = "";
  parts.value = [];
  void run(async signal => {
    const result = await client.GET("/api/v1/asset/models/{id}/bom", {
      params: { path: { id }, query: { page, size: listPageSize } }, signal, cache: "no-store",
    }).then(unwrap);
    if (signal.aborted) return;
    if (result.page !== page || result.total == null || result.size !== listPageSize || !result.items || result.items.some(r => r.modelId !== id || r.equipmentId)) throw new Error("清单归属不符");
    modelNumber.value = model.modelNo ?? "";
    parts.value = result.items;
    pickedModel.value = model;
    partPage.value = page;
    partTotal.value = result.total;
  });
}
select();
</script>
<template>
  <section class="tool-page classes">
    <h1 class="page-heading">
      分类与型号
    </h1>
    <div class="layout">
      <aside>
        <el-button
          :disabled="busy"
          @click="select()"
        >
          根分类
        </el-button>
        <LedgerTree
          kind="class"
          :selected="selected"
          @select="select"
        />
      </aside>
      <article>
        <p
          v-if="notice"
          role="status"
        >
          {{ notice }}
        </p>
        <el-button
          :disabled="busy"
          @click="select(selected)"
        >
          重新读取
        </el-button>
        <h2>{{ row?.name ?? '选择设备分类' }}</h2>
        <p v-if="row">
          {{ row.code }} · 第 {{ row.level }} 级 · 版本 {{ row.version }} · {{ row.enabled ? '启用' : '停用' }}
        </p>
        <fieldset
          v-if="available.includes('edit')"
          :disabled="busy"
        >
          <legend>维护分类</legend>
          <label>名称<input
            v-model="draft.name"
            required
          ></label>
          <label>排序<input
            v-model.number="draft.sort"
            type="number"
            step="1"
          ></label>
          <template v-if="row?.level === modelClassLevel">
            <label>位号前缀<input v-model="draft.tagPrefix"></label>
            <label>强制等级<select v-model="draft.forceCriticality">
              <option value="">按模型计算</option><option
                v-for="level in ['A','B','C']"
                :key="level"
              >{{ level }}</option>
            </select></label>
            <label>默认特种种类<select v-model="draft.defaultSeKind">
              <option value="">未指定</option>
              <option
                v-for="i in items('SE_CATALOG')"
                :key="i.code"
                :value="i.code"
              >{{ i.name }}</option>
            </select></label>
          </template>
          <el-button
            type="primary"
            :disabled="busy || !draft.name?.trim()"
            @click="save('edit')"
          >
            保存分类
          </el-button>
          <label>操作原因<input
            v-model="reason"
            maxlength="300"
            placeholder="启停、绑定模板时必填"
          ></label>
          <el-button
            v-if="available.includes('disable')"
            :disabled="busy || !reason.trim()"
            @click="save('disable')"
          >
            停用
          </el-button>
          <el-button
            v-if="available.includes('enable')"
            :disabled="busy || !reason.trim()"
            @click="save('enable')"
          >
            启用
          </el-button>
        </fieldset>
        <fieldset
          v-if="auth.can('asset:class:edit') && (!selected || (row && (row.level ?? 3) < 3))"
          :disabled="busy"
        >
          <legend>{{ row ? '新增下级分类' : '新增专业根分类' }}</legend>
          <label>分类名称<input v-model="child"></label>
          <template v-if="!selected">
            <label>资产域编码<input
              v-model="domain"
              placeholder="按已启用资产域填写"
            ></label>
            <label>专业<select v-model="specialty">
              <option
                v-for="i in items('SPECIALTY')"
                :key="i.code"
                :value="i.code"
              >{{ i.name }}</option>
            </select></label>
          </template>
          <el-button
            :disabled="busy || !child.trim() || (!selected && (!domain || !specialty))"
            @click="save('create')"
          >
            新增分类
          </el-button>
        </fieldset>
        <template v-if="row?.level === modelClassLevel">
          <h2>子类模板</h2>
          <p v-if="!auth.can('sys:attr:view')">
            当前账号无模板查看权限。
          </p>
          <p v-else-if="bound">
            {{ bound.name }} · {{ bound.currentVersionNo ? '已发布第 ' + bound.currentVersionNo + ' 版' : '尚未发布' }}
          </p>
          <p v-else>
            未查到独立模板。可从已发布模板复制，或在模板设计中为本子类建稿。
          </p>
          <router-link
            v-if="localRegisteredRoute('/attr/templates')"
            :to="{ path: '/attr/templates', query: { template: bound?.id, category: row.id } }"
          >
            打开模板设计与版本
          </router-link>
          <fieldset
            v-if="available.includes('bind-template')"
            :disabled="busy"
          >
            <legend>复制为独立模板</legend>
            <label>来源<select v-model="source">
              <option
                v-for="t in published"
                :key="t.id"
                :value="t.id"
              >{{ t.name }} · {{ t.currentVersionNo }} 版</option>
            </select></label>
            <el-button
              :disabled="busy || !source || !reason.trim()"
              @click="save('bind-template')"
            >
              按所填原因绑定
            </el-button>
          </fieldset>
          <p>
            <router-link
              v-if="localRegisteredRoute('/asset/equipments')"
              :to="{ path: '/asset/equipments', query: { classId: row.id } }"
            >
              按子类查询台账
            </router-link>
          </p>
          <template v-if="models">
            <h2>型号 · {{ models.total }}</h2>
            <p
              v-for="item in models.items"
              :key="item.id"
            >
              {{ item.modelNo }} · 版本 {{ item.version }} · {{ item.enabled ? '启用' : '停用' }}
              <el-button
                v-if="auth.can('asset:bom:edit')"
                :disabled="busy"
                @click="modelBom(item)"
              >
                型号清单
              </el-button>
            </p>
            <el-button
              :disabled="busy || (models.page ?? 1) < 2"
              @click="modelPage((models.page ?? 1) - 1)"
            >
              上一页
            </el-button>
            <el-button
              :disabled="busy || (models.page ?? 1) * 20 >= (models.total ?? 0)"
              @click="modelPage((models.page ?? 1) + 1)"
            >
              下一页
            </el-button>
            <section
              v-if="modelNumber && pickedModel"
              aria-label="型号配件清单"
            >
              <h3>{{ modelNumber }} · 型号版本 {{ pickedModel.version }} · {{ partTotal }} 项</h3>
              <p>仅显示本型号的明细，当前库存未知。</p>
              <p
                v-for="line in parts"
                :key="line.id"
              >
                {{ line.partName }} · 版本 {{ line.version }} · 用量 {{ line.qty ?? '未知' }} {{ line.unit }}
                · 存货编码 {{ line.u8InvCode ?? '未关联' }} · 最低储备 {{ line.minStockQty ?? '未知' }}
                {{ line.keySpare ? ' · 关键备件' : '' }}
              </p>
              <el-button
                :disabled="busy || partPage <= 1"
                @click="modelBom(pickedModel, partPage - 1)"
              >
                清单上一页
              </el-button>
              <span> 第 {{ partPage }} 页 </span>
              <el-button
                :disabled="busy || partPage * 20 >= partTotal"
                @click="modelBom(pickedModel, partPage + 1)"
              >
                清单下一页
              </el-button>
              <router-link
                v-if="localRegisteredRoute('/imports')"
                :to="{ path: '/imports', query: { definition: 'T13_BOM' } }"
              >
                导入型号清单
              </router-link>
            </section>
          </template>
          <router-link
            v-if="localRegisteredRoute('/imports')"
            to="/imports"
          >
            导入制造商、型号或配件清单
          </router-link>
        </template>
      </article>
    </div>
  </section>
</template>
<style scoped>
.classes { padding: 18px; }
.layout { display: grid; grid-template-columns: minmax(240px, 28%) 1fr; gap: 24px; }
fieldset { margin: 16px 0; border: 1px solid var(--c-line); padding: 16px; display: flex; gap: 12px; align-items: end; flex-wrap: wrap; }
label { display: grid; gap: 6px; }
input, select { padding: 7px; border: 1px solid var(--c-line-strong); color: inherit; background: transparent; }
@media (max-width: 760px) { .layout { display: block; } }
</style>
