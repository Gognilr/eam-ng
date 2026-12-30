<script setup lang="ts">
import { computed, onMounted, reactive, ref } from "vue";
import { kb, org, read, useWork, write, type Models } from "./work";
const { auth, run, busy, error, message, lost } = useWork();
const people = ref<Models["PersonOption"][]>([]);
const courses = ref<Models["Edition"][]>([]);
const categories = ref<Models["DictionaryItemView"][]>([]);
const questions = ref<Models["Item"][]>([]);
const previous = ref("");
const pasted = ref("");
const records = ref<Models["Training"][]>([]);
const q = reactive({ category: "", kind: "SINGLE", stem: "", choices: "", explanation: "" });
const answer = ref<string[]>([]);
const options = computed(() => q.kind === "BOOLEAN" ? ["正确", "错误"] : q.choices.split("\n").map(s => s.trim()).filter(Boolean));
const record = reactive({ courseId: "", personId: "", heldAt: "", score: "" });
onMounted(() => run(async () => {
  if (auth.can("knowledge:question:edit")) {
    const dict = await read<Models["DictionaryTypeView"][]>("/api/v1/config/dicts");
    categories.value = dict.find(d => d.code === "QUESTION_CATEGORY")?.items?.filter(i => i.enabled) ?? [];
  }
  if (auth.can("knowledge:training:edit") && auth.can("sys:person:view")) {
    people.value = await read(org + "persons/options");
    courses.value = (await read<Models["Edition"][]>(kb + "documents")).filter(d => d.category === "COURSE" && d.status === "PUBLISHED");
  }
}));
async function list() { questions.value = await read(kb + "questions?category=" + encodeURIComponent(q.category)); }
async function history() { records.value = await read(kb + "internal-trainings?personId=" + record.personId); }
function clearQuestion() {
  previous.value = "";
  answer.value = [];
  q.stem = ""; q.choices = ""; q.explanation = "";
}
function replace(item: Models["Item"]) {
  clearQuestion();
  previous.value = item.id ?? "";
  q.kind = item.kind ?? "SINGLE";
  q.stem = item.stem ?? "";
  q.choices = item.choices?.join("\n") ?? "";
}
function disable(id?: string) {
  if (!id) return;
  void run(async () => {
    await write(kb + "questions/" + id + "/actions/disable", {});
    if (id === previous.value) clearQuestion();
    await list();
  }, "已停用，已抽取的原卷仍可按原题判分。");
}
function importBatch() {
  void run(async () => {
    const kinds: Record<string,string> = { 单选: "SINGLE", 多选: "MULTIPLE", 判断: "BOOLEAN" };
    const items = pasted.value.trim().split(/\r?\n/).map((line, i) => {
      const [label, stem, values, keys, explanation, ...extra] = line.split("\t").map(s => s.trim());
      if (extra.length || !label || !Object.hasOwn(kinds, label) || !stem || !values || !keys || !explanation) {
        throw new Error("第 " + (i + 1) + " 行的题型或列数有误");
      }
      const choices = values.split("|").map(v => v.trim());
      const selected = keys.split(/[,，]/).map(n => String(Number(n) - 1));
      return { category: q.category, kind: kinds[label], stem, choices, answer: selected, explanation };
    });
    await write(kb + "questions/batch", { items });
    pasted.value = "";
    await list();
  }, "整批题目已入库");
}
function save() {
  void run(async () => {
    const id = previous.value;
    await write(kb + "questions" + (id ? "/" + id : ""), { ...q, choices: options.value, answer: answer.value }, id ? "PUT" : "POST");
    clearQuestion();
    await list();
  }, "已入库。试卷只显示题干和选项。");
}
function register() {
  void run(async () => {
    await write(kb + "internal-trainings", { ...record, heldAt: new Date(record.heldAt).toISOString(), score: record.score === "" ? undefined : Number(record.score) });
    await history();
  }, "培训履历已更新");
}
</script>
<template>
  <p
    v-if="error"
    role="alert"
  >
    {{ error }}
  </p><p
    v-if="message"
    role="status"
  >
    {{ message }}
  </p>
  <fieldset
    v-if="!lost"
    :disabled="busy"
    class="inspection-stack"
  >
    <form
      v-if="auth.can('knowledge:question:edit')"
      class="inspection-panel"
      @submit.prevent="save"
    >
      <h2>编制试题</h2>
      <div class="inspection-line">
        <select
          v-model="q.category"
          required
          @change="clearQuestion();pasted='';run(list)"
        >
          <option
            disabled
            value=""
          >
            题库分类
          </option><option
            v-for="c in categories"
            :key="c.code"
            :value="c.code"
          >
            {{ c.name }}
          </option>
        </select>
        <select
          v-model="q.kind"
          @change="answer=[]"
        >
          <option value="SINGLE">
            单选
          </option><option value="MULTIPLE">
            多选
          </option><option value="BOOLEAN">
            判断
          </option>
        </select>
      </div>
      <input
        v-model="q.stem"
        required
        placeholder="题干"
      >
      <textarea
        v-if="q.kind !== 'BOOLEAN'"
        v-model="q.choices"
        rows="4"
        required
        placeholder="一行一个选项"
        @input="answer=[]"
      />
      <div class="inspection-line">
        选择正确项
        <label
          v-for="(choice,index) in options"
          :key="index"
        ><input
          v-model="answer"
          type="checkbox"
          :value="String(index)"
        > {{ choice }}</label>
      </div>
      <textarea
        v-model="q.explanation"
        required
        placeholder="答案解析"
      />
      <button :disabled="q.kind === 'MULTIPLE' ? answer.length < 2 : answer.length !== 1">
        {{ previous ? "保存修订，保留旧卷" : "保存试题" }}
      </button>
      <button
        v-if="previous"
        type="button"
        @click="clearQuestion"
      >
        取消修订
      </button>
      <details v-if="q.category">
        <summary>批量粘贴当前分类试题</summary>
        <p>从表格复制五列，每题一行。依次为题型（单选、多选或判断）、题干、选项、正确序号、解析。选项以 | 分隔，序号从 1 开始，多个序号用逗号分隔。</p>
        <textarea
          v-model="pasted"
          rows="6"
          autocomplete="off"
          placeholder="在此粘贴五列内容"
        />
        <button
          type="button"
          :disabled="!pasted.trim()"
          @click="importBatch"
        >
          整批保存
        </button>
      </details>
      <p
        v-for="item in questions"
        :key="item.id"
      >
        {{ item.stem }}　{{ item.choices?.join(' / ') }}
        <button
          type="button"
          @click="replace(item)"
        >
          修订
        </button>
        <button
          type="button"
          @click="disable(item.id)"
        >
          停用
        </button>
      </p>
    </form>
    <form
      v-if="auth.can('knowledge:training:edit')"
      class="inspection-panel"
      @submit.prevent="register"
    >
      <h2>内部培训登记</h2>
      <div class="inspection-grid">
        <label>参加人员<select
          v-model="record.personId"
          required
          @change="run(history)"
        ><option
          v-for="p in people"
          :key="p.id"
          :value="p.id"
        >{{ p.name }}</option></select></label>
        <label>课程原版<select
          v-model="record.courseId"
          required
        ><option
          v-for="d in courses"
          :key="d.id"
          :value="d.id"
        >{{ d.title }} · 第 {{ d.revision }} 版</option></select></label>
        <label>培训时间<input
          v-model="record.heldAt"
          type="datetime-local"
          required
        ></label>
        <label>成绩（可选）<input
          v-model="record.score"
          type="number"
          min="0"
          max="100"
        ></label>
      </div>
      <button>登记并查回</button>
      <p
        v-for="r in records"
        :key="r.heldAt"
      >
        <router-link :to="'/knowledge/documents/'+r.courseId">
          课程原件
        </router-link>　{{ r.heldAt }}　{{ r.score ?? '未考试' }}
      </p>
    </form>
  </fieldset>
</template>
