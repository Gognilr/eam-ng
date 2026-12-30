<script setup lang="ts">
import { onMounted, reactive, ref } from "vue";
import { attach, firstFile, org, read, textList, useWork, write, type Models } from "./work";
const { auth, run, busy, error, message, lost, current } = useWork();
const people = ref<Models["PersonOption"][]>([]);
const posts = ref<Models["OrgPostView"][]>([]);
const types = ref<Models["QualificationTypeView"][]>([]);
const assignments = ref<Models["PersonPostView"][]>([]);
const qualifications = ref<Models["QualificationView"][]>([]);
const person = ref("");
const edit = reactive<Models["PersonPostView"]>({});
const cert = reactive({ typeCode: "", certNo: "", issuer: "", validFrom: "", validTo: "", locations: "", specialties: "" });
const proof = ref<File>();
const reason = ref("");
const simulation = ref<Models["SimulationResult"]>();
const scope = reactive({ userId: "", docType: "CONTRACTOR_COMPANY" });
function reset() { Object.assign(edit, { id: undefined, postId: "", startDate: "", endDate: "", primaryPost: false, version: undefined }); }
async function load() {
  reset(); qualifications.value = []; assignments.value = [];
  if (!person.value) return;
  assignments.value = await read(org + "person-posts?personId=" + person.value);
  if (auth.can("sys:qual:view")) qualifications.value = await read(org + "qualifications?personId=" + person.value);
}
onMounted(() => run(async () => {
  people.value = await read(org + "persons/options");
  if (auth.can("sys:org:view")) posts.value = await read(org + "posts");
  if (auth.can("sys:qual:edit")) types.value = await read(org + "qualification-types");
  reset();
}));
function savePost() {
  void run(async () => {
    await write(org + "person-posts" + (edit.id ? "/" + edit.id : ""), { personId: person.value, postId: edit.postId,
      primaryPost: edit.primaryPost, startDate: edit.startDate, endDate: edit.endDate || undefined, version: edit.version }, edit.id ? "PUT" : "POST");
    await load();
  }, "已按原任职版本办理，当前权限由服务端重新计算");
}
function grant() {
  void run(async () => {
    const file = await attach(proof.value, "QUALIFICATION");
    if (!current()) return;
    await write(org + "qualifications", { personId: person.value, typeCode: cert.typeCode, certNo: cert.certNo || undefined,
      validFrom: cert.validFrom, validTo: cert.validTo || undefined, issuer: cert.issuer || undefined,
      locationIds: textList(cert.locations), specialtyCodes: textList(cert.specialties), attachmentFileIds: file ? [file] : [] });
    await load();
  }, "已重新读取人员资格");
}
function revoke(row: Models["QualificationView"]) {
  void run(async () => { await write(org + "qualifications/" + row.id + "/actions/revoke", { version: row.version, reason: reason.value }); await load(); }, "已撤销并保留原记录");
}
function simulate() {
  void run(async () => { simulation.value = undefined; simulation.value = await write<Models["SimulationResult"]>("/api/v1/authz/simulate", scope); });
}
</script>
<template>
  <h1>人员任职与资格</h1>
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
    class="inspection-stack"
    :disabled="busy"
  >
    <label>人员　<select
      v-model="person"
      @change="run(load)"
    ><option
       disabled
       value=""
     >选择当前可见人员</option>
      <option
        v-for="p in people"
        :key="p.id"
        :value="p.id"
      >{{ p.name }}</option></select></label>
    <section
      v-if="person"
      class="inspection-panel"
    >
      <h2>任职历史</h2>
      <div
        v-for="r in assignments"
        :key="r.id"
        class="row"
      >
        <strong>{{ posts.find(p => p.id === r.postId)?.name ?? r.postId }}</strong><span>{{ r.primaryPost ? '主岗' : '兼职' }}　{{ r.startDate }} 至 {{ r.endDate ?? '长期' }}</span>
        <button
          v-if="auth.can('sys:person:edit')"
          @click="reset();Object.assign(edit,r)"
        >
          调整任期
        </button>
      </div>
      <form
        v-if="auth.can('sys:person:edit')"
        class="inspection-line"
        @submit.prevent="savePost"
      >
        <select
          v-model="edit.postId"
          required
          :disabled="!!edit.id"
        >
          <option
            v-for="p in posts"
            :key="p.id"
            :value="p.id"
          >
            {{ p.name }}
          </option>
        </select>
        <label><input
          v-model="edit.primaryPost"
          type="checkbox"
        > 主岗</label>
        <label>起 <input
          v-model="edit.startDate"
          required
          type="date"
        ></label><label>止 <input
          v-model="edit.endDate"
          type="date"
        ></label>
        <button>{{ edit.id ? '变更任期' : '新增任职' }}</button><button
          type="button"
          @click="reset"
        >
          清空
        </button>
      </form>
    </section>
    <section
      v-if="person && auth.can('sys:qual:view')"
      class="inspection-panel"
    >
      <h2>资格与授权</h2>
      <form
        v-if="auth.can('sys:qual:edit')"
        class="inspection-grid"
        @submit.prevent="grant"
      >
        <label>资格类型<select
          v-model="cert.typeCode"
          required
        ><option
          v-for="q in types"
          :key="q.code"
          :value="q.code"
        >{{ q.name }} · {{ q.scopeKind }}</option></select></label>
        <label>证号<input v-model="cert.certNo"></label><label>签发单位<input v-model="cert.issuer"></label>
        <label>有效期起<input
          v-model="cert.validFrom"
          type="date"
          required
        ></label><label>有效期止<input
          v-model="cert.validTo"
          type="date"
        ></label>
        <label>位置编号（逗号分隔）<input v-model="cert.locations"></label><label>专业编码（逗号分隔）<input v-model="cert.specialties"></label>
        <label>资格附件<input
          type="file"
          @change="proof=firstFile($event)"
        ></label><button>授予资格</button>
      </form>
      <input
        v-if="auth.can('sys:qual:edit')"
        v-model="reason"
        placeholder="撤销时填写原因"
      >
      <div
        v-for="q in qualifications"
        :key="q.id"
        class="row"
      >
        <strong>{{ q.typeCode }}　{{ q.certNo }}</strong>{{ q.validFrom }} 至 {{ q.validTo ?? '长期' }}　{{ q.status }}　{{ q.revokedReason }}
        <button
          v-if="auth.can('sys:qual:edit') && q.status === 'ACTIVE'"
          :disabled="!reason.trim()"
          @click="revoke(q)"
        >
          撤销资格
        </button>
      </div>
    </section>
    <form
      v-if="auth.can('sys:role:edit')"
      class="inspection-panel"
      @submit.prevent="simulate"
    >
      <h2>授权模拟</h2><div class="inspection-line">
        <input
          v-model="scope.userId"
          required
          placeholder="账号编号"
        ><input
          v-model="scope.docType"
          required
          placeholder="单据类型"
        ><button>查看当前权限和范围</button>
      </div>
      <pre v-if="simulation">{{ simulation.permissions?.join('、') }}{{ simulation.grants }}</pre>
    </form>
  </fieldset>
</template>
