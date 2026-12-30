<script setup lang="ts">
import { computed, ref, watch } from "vue";
import { errorMessage } from "@/api/problem";
import { inspection, type InspectionSchema as S } from "@/api/inspection";
import PageList from "@/components/PageList/PageList.vue";
import CheckItemEditor from "../components/CheckItemEditor.vue";
import ReferencePicker from "../components/ReferencePicker.vue";
import { itemTypes, layers, states } from "../labels";
import type { Choice } from "../references";
import { pageSize, useInspectionRead, useInspectionWrite, validVersion } from "../requests";
import { describeDifference, propagationRequest } from "../standard-input";

const mode = ref<"class" | "equipment">("class");
const selected = ref<Choice>();
const layer = ref<S["CheckDefinition"]["layer"]>();
const page = ref(1);
const edit = ref<S["CheckItem"] | "new">();
const preview = ref<S["PropagationPreview"]>();
const previewRequest = ref<S["StandardSelection"]>();
const notice = ref("");
const comparison = ref(false);
const appliedLayer = ref<S["CheckDefinition"]["layer"]>();
const write = useInspectionWrite();
const { busy: saving, failure, conflict, missing } = write;
const list = useInspectionRead(
  () => (selected.value ? { id: selected.value.id, mode: mode.value } : undefined),
  ({ id, mode }, signal) =>
    mode === "class" ? inspection.standard(id, signal) : inspection.equipmentItems(id, signal),
);
const options = useInspectionRead(
  () => (edit.value ? true : undefined),
  (_, signal) => inspection.checkOptions(signal),
);
const compare = useInspectionRead(
  () => (mode.value === "equipment" && comparison.value ? selected.value?.id : undefined),
  inspection.differences,
);
const applicable = useInspectionRead(
  () =>
    mode.value === "equipment" && selected.value && appliedLayer.value
      ? { id: selected.value.id, layer: appliedLayer.value }
      : undefined,
  ({ id, layer }, signal) => inspection.applicable(id, layer, signal),
);
const checks = computed(() =>
  (list.data.value ?? []).filter((item) => !layer.value || item.item?.layer === layer.value),
);
const pageRows = computed(() =>
  checks.value.slice((page.value - 1) * pageSize, page.value * pageSize),
);

watch(
  [mode, selected],
  () => {
    edit.value = undefined;
    preview.value = previewRequest.value = undefined;
    comparison.value = false;
    appliedLayer.value = undefined;
    notice.value = "";
    page.value = 1;
    write.reset();
  },
  { flush: "sync" },
);
watch(layer, () => {
  page.value = 1;
});

function changeMode() {
  selected.value = undefined;
  mode.value = mode.value === "class" ? "equipment" : "class";
}

function refresh() {
  edit.value = undefined;
  preview.value = previewRequest.value = undefined;
  write.reset();
  list.refresh();
  compare.refresh();
  applicable.refresh();
}

function save(item: S["CheckDefinition"]) {
  if (!selected.value || !edit.value) return;
  const id = selected.value.id;
  const original = edit.value === "new" ? undefined : edit.value;
  if (original && (!original.id || !validVersion(original.version))) return;
  const body = { version: original?.version, item };
  const send = mode.value === "class" ? inspection.saveStandard : inspection.saveEquipmentItem;
  void write.submit(
    [mode.value, id, original?.id, body],
    (key, signal) => send(id, original?.id, body, key, signal),
    () => {
      notice.value = "检查项已保存。";
      refresh();
    },
  );
}

function prepare(item: S["CheckItem"]) {
  if (!selected.value || !item.id || !validVersion(item.version)) return;
  const body = { classId: selected.value.id, itemId: item.id, version: item.version };
  preview.value = previewRequest.value = undefined;
  void write.submit(
    body,
    (_, signal) => inspection.preview(body, signal),
    (result) => {
      previewRequest.value = body;
      preview.value = result;
    },
  );
}

function confirm() {
  if (!preview.value || !previewRequest.value) return;
  try {
    const body = propagationRequest(previewRequest.value, preview.value);
    void write.submit(
      body,
      (_, signal) => inspection.propagate(body, signal),
      (result) => {
        notice.value =
          typeof result.updated === "number"
            ? `已下发，更新 ${result.updated} 台设备的继承检查项。`
            : "服务器已确认下发。";
        refresh();
      },
    );
  } catch (error) {
    failure.value = errorMessage(error);
  }
}
</script>

<template>
  <div class="inspection-stack">
    <PageList
      title="检查标准"
      :page="page"
      :page-size="pageSize"
      :total="checks.length"
      @page-change="page = $event"
    >
      <template #filters>
        <fieldset
          :disabled="saving"
          class="inspection-stack"
        >
          <div class="inspection-line">
            <strong>{{ mode === "class" ? "子类默认标准" : "单台设备检查项" }}</strong>
            <button
              type="button"
              @click="changeMode"
            >
              切换至{{ mode === "class" ? "单台设备" : "子类标准" }}
            </button>
            <label>层次
              <select v-model="layer">
                <option :value="undefined">全部</option>
                <option
                  v-for="(name, code) in layers"
                  :key="code"
                  :value="code"
                >
                  {{ name }}
                </option>
              </select>
            </label>
          </div>
          <ReferencePicker
            :key="mode"
            :kind="mode === 'class' ? 'class' : 'standard-equipment'"
            :caption="mode === 'class' ? '设备子类' : '设备'"
            :selected="selected"
            clearable
            @select="selected = $event"
            @clear="selected = undefined"
          />
          <div
            v-if="mode === 'equipment' && selected && list.data.value"
            class="inspection-line"
          >
            <button
              type="button"
              @click="comparison = !comparison"
            >
              {{ comparison ? "收起继承差异" : "查看继承差异" }}
            </button>
            <button
              type="button"
              :disabled="!layer"
              @click="appliedLayer = layer"
            >
              按设备当前状态预览
            </button>
          </div>
        </fieldset>
      </template>
      <div class="inspection-stack">
        <p
          v-if="notice"
          role="status"
        >
          {{ notice }}
        </p>
        <p
          v-if="failure"
          role="alert"
        >
          {{ failure }}
        </p>
        <button
          v-if="conflict"
          type="button"
          @click="refresh"
        >
          刷新原标准或设备检查项
        </button>
        <p v-if="!selected">
          请选择{{ mode === "class" ? "设备子类" : "设备" }}。
        </p>
        <p
          v-else-if="list.busy.value"
          role="status"
        >
          正在读取检查项…
        </p>
        <p
          v-else-if="list.failure.value"
          role="alert"
        >
          {{ list.failure.value }}
          <button
            type="button"
            @click="refresh"
          >
            重新读取
          </button>
        </p>
        <template v-else-if="list.data.value && !missing">
          <div class="inspection-line">
            <button
              type="button"
              :disabled="saving || conflict || !!edit || !!preview"
              @click="edit = 'new'"
            >
              新增检查项
            </button>
          </div>
          <p v-if="!pageRows.length">
            当前条件没有检查项。
          </p>
          <div
            v-else
            class="inspection-table"
          >
            <table>
              <thead>
                <tr>
                  <th scope="col">
                    检查项
                  </th>
                  <th scope="col">
                    层次 / 类型
                  </th>
                  <th scope="col">
                    来源
                  </th>
                  <th scope="col">
                    版本 / 状态
                  </th>
                  <th scope="col">
                    操作
                  </th>
                </tr>
              </thead>
              <tbody>
                <tr
                  v-for="row in pageRows"
                  :key="row.id"
                >
                  <td>{{ row.item?.code }} {{ row.item?.name }}</td>
                  <td>
                    {{
                      row.item ? layers[row.item.layer] + " / " + itemTypes[row.item.itemType] : "—"
                    }}
                  </td>
                  <td>
                    {{
                      mode === "class"
                        ? "子类默认"
                        : row.sourceStdItemId
                          ? row.customized
                            ? "已定制"
                            : "继承"
                          : "单机新增"
                    }}
                  </td>
                  <td>{{ row.version ?? "—" }} / {{ row.item?.enabled ? "启用" : "停用" }}</td>
                  <td class="inspection-line">
                    <button
                      v-if="row.item && row.id && validVersion(row.version)"
                      type="button"
                      :disabled="saving || conflict || !!edit || !!preview"
                      @click="edit = row"
                    >
                      编辑
                    </button>
                    <button
                      v-if="mode === 'class'"
                      type="button"
                      :disabled="
                        saving ||
                          conflict ||
                          !!edit ||
                          !!preview ||
                          !row.id ||
                          !validVersion(row.version)
                      "
                      @click="prepare(row)"
                    >
                      预览下发
                    </button>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </template>
      </div>
    </PageList>
    <section
      v-if="edit && !missing"
      class="inspection-panel"
    >
      <h2>{{ edit === "new" ? "新增检查项" : "编辑检查项" }}</h2>
      <p v-if="edit !== 'new' && mode === 'equipment' && edit.sourceStdItemId && !edit.customized">
        保存会将此继承项标为单台定制，后续下发保留本次定制。
      </p>
      <p
        v-if="options.busy.value"
        role="status"
      >
        正在读取检查选项…
      </p>
      <p
        v-else-if="options.failure.value"
        role="alert"
      >
        {{ options.failure.value }}
        <button
          type="button"
          @click="options.refresh"
        >
          重试
        </button>
        <button
          type="button"
          @click="edit = undefined"
        >
          取消
        </button>
      </p>
      <fieldset
        v-else-if="options.data.value"
        :disabled="saving || conflict"
      >
        <CheckItemEditor
          :original="edit === 'new' ? undefined : edit.item"
          :initial-layer="layer"
          :options="options.data.value"
          @save="save"
          @cancel="edit = undefined"
        />
      </fieldset>
      <p
        v-if="failure"
        role="alert"
      >
        {{ failure }}
      </p>
    </section>
    <section
      v-if="preview && !missing"
      class="inspection-panel"
    >
      <h2>下发预览 · {{ preview.standard?.item?.name }} · 版本 {{ preview.standard?.version }}</h2>
      <p>
        将更新 {{ preview.affected ?? "—" }} 台设备的继承项。定制、缺失和其他分类的检查项保留原状。
      </p>
      <ul>
        <li
          v-for="row in preview.equipment"
          :key="row.equipmentId"
        >
          {{ row.equipCode }} {{ row.name }} · {{ describeDifference(row.difference) }}
        </li>
      </ul>
      <div class="inspection-line">
        <button
          type="button"
          class="inspection-primary"
          :disabled="saving || conflict || !preview.affected"
          @click="confirm"
        >
          确认下发此版本
        </button>
        <button
          type="button"
          :disabled="saving"
          @click="
            preview = undefined;
            previewRequest = undefined;
          "
        >
          关闭预览
        </button>
      </div>
      <p
        v-if="failure"
        role="alert"
      >
        {{ failure }}
      </p>
    </section>
    <section
      v-if="comparison && !missing"
      class="inspection-panel"
    >
      <h2>设备继承差异</h2>
      <p
        v-if="compare.busy.value"
        role="status"
      >
        正在读取继承差异…
      </p>
      <p
        v-else-if="compare.failure.value"
        role="alert"
      >
        {{ compare.failure.value }}
      </p>
      <p v-else-if="!compare.data.value?.items?.length">
        没有差异记录。
      </p>
      <ul v-else>
        <li
          v-for="(row, index) in compare.data.value.items"
          :key="index"
        >
          {{ row.equipmentItem?.item?.name ?? row.standard?.item?.name }} ·
          {{ describeDifference(row.difference) }}
          <span v-if="row.equipmentItem?.sourceVersion !== undefined">
            · 继承版本 {{ row.equipmentItem.sourceVersion }}</span>
        </li>
      </ul>
    </section>
    <section
      v-if="appliedLayer && !missing"
      class="inspection-panel"
    >
      <h2>{{ layers[appliedLayer] }} · 按当前状态预览</h2>
      <p
        v-if="applicable.busy.value"
        role="status"
      >
        正在读取适用检查项…
      </p>
      <p
        v-else-if="applicable.failure.value"
        role="alert"
      >
        {{ applicable.failure.value }}
      </p>
      <template v-else-if="applicable.data.value">
        <p v-if="applicable.data.value.equipment?.useStatus">
          当前状态 ·
          {{
            states[applicable.data.value.equipment.useStatus as keyof typeof states] ?? "见设备档案"
          }}
        </p>
        <p v-if="applicable.data.value.skipReason">
          服务端判定跳过 · {{ applicable.data.value.skipReason }}
        </p>
        <p v-else-if="!applicable.data.value.items?.length">
          当前没有适用检查项。
        </p>
        <ul v-else>
          <li
            v-for="row in applicable.data.value.items"
            :key="row.id"
          >
            {{ row.item?.name }}
          </li>
        </ul>
      </template>
    </section>
  </div>
</template>
