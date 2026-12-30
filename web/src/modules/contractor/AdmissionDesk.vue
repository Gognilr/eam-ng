<script setup lang="ts">
import { computed, onMounted, reactive, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import { attach, ctr, firstFile, kb, org, read, useWork, write, type Models } from "../knowledge/work";
const { auth, run, busy, error, message, lost, current } = useWork();
const route = useRoute();
const router = useRouter();
const training = route.meta.menuPath === "/contractor/training";
const companies = ref<Models["Company"][]>([]);
const data = ref<Models["Dossier"]>();
const units = ref<Models["OrgUnitView"][]>([]);
const types = ref<Models["Type"][]>([]);
const dict = ref<Models["DictionaryTypeView"][]>([]);
const options = (code: string) => dict.value.find(d => d.code === code)?.items?.filter(i => i.enabled) ?? [];
const company = ref(String(route.params.id ?? ""));
const person = ref("");
const selected = computed(() => data.value?.persons?.find(p => p.id === person.value));
const actions = computed(() => (person.value ? selected.value : data.value?.company)?.availableActions ?? []);
const editing = ref(false);
const query = ref("");
const form = reactive({ name: "", creditCode: "", tags: "", ownerOrgId: "", specialty: "", linkedOrgId: "",
  contact: "", validFrom: "", validTo: "" });
const credential = reactive({ kind: "COMPANY", typeCode: "", issuer: "", number: "", validFrom: "", validTo: "", critical: false });
const proof = ref<File>();
const reason = ref("");
const end = ref("");
const evaluation = reactive({ safety: "", quality: "", progress: "", note: "" });
const courses = ref<Models["Edition"][]>([]);
const schemes = ref<Models["Scheme"][]>([]);
const records = ref<Models["ExamResult"][]>([]);
const scheme = reactive({ code: "", name: "", courseId: "", entryType: "", level: "", passScore: "", maxRetries: "", validMonths: "" });
const rules = ref([{ category: "", count: "" }]);
const reveal = ref("");
const labels: Record<string, string> = { FACTORY: "厂级", WORKSHOP: "车间级", TEAM: "作业组级", NOTICE: "告知",
  CONSTRUCTION: "施工", SERVICE: "技术服务", INSPECTION: "检验检测", APPROVED: "已通过", REVIEWING: "审核中",
  RETURNED: "已退回", REJECTED: "已驳回", WITHDRAWN: "已撤回", STALE: "资料变化，未生效" };
const time = (value: string) => new Date(value + ":00+08:00").toISOString();
const local = (value?: string) => value ? new Date(Date.parse(value) + 8 * 3600000).toISOString().slice(0,16) : "";
const unitName = (id?: string) => units.value.find(u => u.id === id)?.name ?? id;
async function choose() {
  reveal.value = ""; records.value = []; reason.value = ""; proof.value = undefined;
  Object.assign(credential, { kind: person.value ? "CERT" : "COMPANY", typeCode: "", number: "", issuer: "", validFrom: "", validTo: "", critical: false });
  if (person.value && auth.can("contractor:exam:view")) records.value = await read(ctr + "training-records?personId=" + person.value);
}
async function reload() {
  reveal.value = "";
  companies.value = await read(ctr + "companies");
  if (company.value) data.value = await read(ctr + "companies/" + company.value);
  if (training) schemes.value = await read(ctr + "exam-schemes");
  await choose();
}
onMounted(() => run(async () => {
  if (route.params.review) company.value = await read(ctr + "admissions/" + route.params.review);
  await reload();
  dict.value = await read("/api/v1/config/dicts");
  if (auth.can("sys:org:view")) units.value = await read(org + "units");
  if (auth.can("contractor:person:view")) types.value = await read(ctr + "certificate-types");
  if (training && auth.can("contractor:exam:edit")) courses.value = (await read<Models["Edition"][]>(kb + "documents"))
    .filter(d => d.category === "COURSE" && d.status === "PUBLISHED");
}));
function begin() {
  const d = data.value?.company;
  if (d) Object.assign(form, { name: d.name, creditCode: d.creditCode ?? "", tags: d.tags ?? "", ownerOrgId: d.ownerOrgId,
    specialty: d.specialty, linkedOrgId: d.linkedOrgId ?? "", validFrom: local(d.validFrom), validTo: local(d.validTo), contact: "" });
  editing.value = true;
}
function save() {
  void run(async () => {
    const id = company.value;
    const result = await write<Models["Company"]>(ctr + "companies" + (id ? "/" + id : ""), { ...form,
      version: data.value?.company?.version, linkedOrgId: form.linkedOrgId || undefined, validFrom: time(form.validFrom),
      validTo: form.validTo ? time(form.validTo) : undefined }, id ? "PUT" : "POST");
    if (!current()) return;
    editing.value = false; form.contact = "";
    if (id) await reload();
    else await router.push("/contractor/companies/" + result.id);
  }, "档案已保存，请按新原件送审");
}
function act(relative: string, body: unknown, path = "companies/" + company.value + "/") {
  void run(async () => { await write(ctr + path + relative, body); await reload(); }, "已办理并查回当前资格");
}
function addCredential() {
  void run(async () => {
    const fileId = await attach(proof.value, "QUALIFICATION");
    if (!current()) return;
    await write(ctr + "companies/" + company.value + "/credentials", { ...credential, personId: person.value || undefined, fileId });
    await reload();
  }, "证照已归档");
}
function showNumber() {
  void run(async () => {
    const key = person.value;
    const row = await write<Models["Identity"]>(ctr + "persons/" + key + "/actions/reveal", {});
    if (current() && key === person.value) reveal.value = row.number ?? "";
  });
}
function addScheme() {
  const draw = scheme.entryType === "INSPECTION" ? [] : rules.value.map(r => ({ category: r.category, count: Number(r.count) }));
  act("exam-schemes", { ...scheme, passScore: Number(scheme.passScore), maxRetries: Number(scheme.maxRetries),
    validMonths: Number(scheme.validMonths), rules: draw }, "");
}
</script>
<template>
  <div class="inspection-line">
    <h1>{{ training ? '培训与考试' : '承包商准入' }}</h1>
    <router-link
      v-if="!training && company"
      to="/contractor"
    >
      单位名录
    </router-link>
    <router-link
      v-if="!training && auth.can('contractor:exam:view')"
      to="/contractor/training"
    >
      培训与成绩
    </router-link>
  </div>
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
    <section
      v-if="training"
      class="inspection-panel"
    >
      <h2>考试方案</h2>
      <div
        v-for="s in schemes"
        :key="s.id"
        class="row"
      >
        <strong>{{ s.name }} · {{ s.code }}</strong><span>{{ labels[s.entryType ?? ''] }} / {{ labels[s.level ?? ''] }}</span>
        <router-link :to="'/knowledge/documents/'+s.courseId">
          课件原版
        </router-link>
        <span>合格 {{ s.passScore }} 分 · 补考 {{ s.maxRetries }} 次 · 有效 {{ s.validMonths }} 个月</span>
      </div>
      <details v-if="auth.can('contractor:exam:edit')">
        <summary>编制新方案</summary>
        <form
          class="inspection-stack"
          @submit.prevent="addScheme"
        >
          <div class="inspection-grid">
            <label>编码<input
              v-model="scheme.code"
              required
            ></label><label>名称<input
              v-model="scheme.name"
              required
            ></label>
            <label>课件<select
              v-model="scheme.courseId"
              required
            ><option
              v-for="c in courses"
              :key="c.id"
              :value="c.id"
            >{{ c.title }} · 第 {{ c.revision }} 版</option></select></label>
            <label>入厂类型<select
              v-model="scheme.entryType"
              required
              @change="scheme.level=''"
            ><option
              v-for="t in ['CONSTRUCTION','SERVICE','INSPECTION']"
              :key="t"
              :value="t"
            >{{ labels[t] }}</option></select></label>
            <label>教育级别<select
              v-model="scheme.level"
              required
            ><option
              v-for="l in scheme.entryType === 'CONSTRUCTION' ? ['FACTORY','WORKSHOP','TEAM'] : ['NOTICE']"
              :key="l"
              :value="l"
            >{{ labels[l] }}</option></select></label>
            <label>合格线<input
              v-model="scheme.passScore"
              required
              type="number"
              min="0"
              max="100"
            ></label>
            <label>补考次数<input
              v-model="scheme.maxRetries"
              required
              type="number"
              min="0"
            ></label>
            <label>有效月数<input
              v-model="scheme.validMonths"
              required
              type="number"
              min="1"
            ></label>
          </div>
          <template v-if="scheme.entryType !== 'INSPECTION'">
            <div
              v-for="(r,i) in rules"
              :key="i"
              class="inspection-line"
            >
              <select
                v-model="r.category"
                required
              >
                <option
                  disabled
                  value=""
                >
                  抽题分类
                </option><option
                  v-for="c in options('QUESTION_CATEGORY')"
                  :key="c.code"
                  :value="c.code"
                >
                  {{ c.name }}
                </option>
              </select>
              <label>题数<input
                v-model="r.count"
                type="number"
                required
                min="1"
              ></label><button
                v-if="rules.length>1"
                type="button"
                @click="rules.splice(i,1)"
              >
                移除
              </button>
            </div>
            <button
              type="button"
              @click="rules.push({category:'',count:''})"
            >
              增加分类
            </button>
          </template>
          <button>保存方案</button>
        </form>
      </details>
      <label>查询成绩　<select
        v-model="company"
        @change="person='';data=undefined;run(reload)"
      ><option
        v-for="co in companies"
        :key="co.id"
        :value="co.id"
      >{{ co.name }}</option></select></label>
    </section>
    <section
      v-if="!training && !company"
      class="inspection-panel"
    >
      <div class="inspection-line">
        <input
          v-model="query"
          placeholder="单位名称或信用代码"
        >
        <button
          v-if="auth.can('contractor:company:edit')"
          @click="begin"
        >
          新增单位
        </button>
      </div>
      <div
        v-for="d in companies.filter(c=>[c.name,c.creditCode].join(' ').includes(query))"
        :key="d.id"
        class="row"
      >
        <router-link :to="'/contractor/companies/'+d.id">
          {{ d.name }}
        </router-link>{{ unitName(d.ownerOrgId) }} · {{ d.specialty }}
        <span>{{ d.blocked ? '限制中' : d.admitted ? '准入有效至 '+d.admittedUntil : '未取得当前准入' }}</span>
      </div>
    </section>
    <form
      v-if="editing"
      class="inspection-panel"
      @submit.prevent="save"
    >
      <h2>单位原件</h2>
      <div class="inspection-grid">
        <label>单位名称<input
          v-model="form.name"
          required
        ></label><label>信用代码<input
          v-model="form.creditCode"
          required
          pattern="[0-9A-Z]{18}"
          :readonly="!!data?.company?.creditCode"
        ></label>
        <label>类型标签<input
          v-model="form.tags"
          required
        ></label><label>联系人<input
          v-model="form.contact"
          required
          autocomplete="off"
        ></label>
        <label>属地<input
          v-model="form.ownerOrgId"
          list="units"
          required
          :readonly="!!company"
        ></label>
        <label>专业编码<input
          v-model="form.specialty"
          required
          :readonly="!!company"
        ></label>
        <label>驻厂对应组织（可选）<input
          v-model="form.linkedOrgId"
          list="units"
        ></label>
        <datalist id="units">
          <option
            v-for="u in units"
            :key="u.id"
            :value="u.id"
          >
            {{ u.name }}
          </option>
        </datalist>
        <label>名录有效起（北京时间）<input
          v-model="form.validFrom"
          type="datetime-local"
          required
        ></label>
        <label>名录有效止<input
          v-model="form.validTo"
          type="datetime-local"
        ></label>
      </div>
      <div class="inspection-line">
        <button>保存并重新送审准备</button><button
          type="button"
          @click="editing=false;form.contact=''"
        >
          取消
        </button>
      </div>
    </form>
    <template v-if="data?.company">
      <section class="inspection-panel">
        <div class="inspection-line">
          <h2>{{ data.company.name }}</h2><span>{{ data.company.creditCode }} · {{ data.company.tags }} · {{ data.company.specialty }}</span>
          <span v-if="data.company.linkedOrgId">驻厂组织 {{ unitName(data.company.linkedOrgId) }}</span>
          <span>{{ data.company.admitted ? '准入有效至 '+data.company.admittedUntil : '当前未准入' }}</span>
          <button
            v-if="!training && data.company.availableActions?.includes('edit')"
            @click="begin"
          >
            编辑档案
          </button>
          <button
            v-if="!training && data.company.availableActions?.includes('submit')"
            @click="act('actions/submit',{version:data.company.version})"
          >
            提交准入审核
          </button>
        </div>
        <details
          v-for="review in data.admissions"
          :key="review.id"
          :open="route.params.review===review.id"
        >
          <summary>{{ review.createdAt }}　{{ labels[review.status ?? ''] }}　{{ review.validTo }} · 送审原版</summary>
          <pre>{{ review.original }}</pre>
        </details>
        <label v-if="auth.can('contractor:person:view')">当前对象　
          <select
            v-model="person"
            @change="run(choose)"
          ><option value="">单位</option><option
            v-for="p in data.persons"
            :key="p.id"
            :value="p.id"
          >{{ p.name }} · {{ p.identityMask }}</option></select>
        </label>
        <p v-if="data.company.availableActions?.includes('enroll')">
          请在受信终端进入“人员建档”，由本人阅读并签名后采集照片和证件。
        </p>
        <div
          v-if="selected"
          class="inspection-line"
        >
          <strong>{{ selected.evidence?.blocked ? '限制中' : '未列入限制' }} · {{ selected.evidence?.insured ? '保险有效' : '无有效保险' }}</strong>
          <span>在有效期内的证书 {{ selected.evidence?.certificates?.join('、') || '无' }}</span>
          <span>教育 {{ selected.evidence?.passedLevels?.join('、') || '未达标' }}</span>
          <button
            v-if="actions.includes('reveal')"
            @click="showNumber"
          >
            审计显号
          </button>
        </div>
        <el-dialog
          v-if="reveal"
          :model-value="true"
          title="受控查看"
          destroy-on-close
          @close="reveal=''"
        >
          {{ reveal }}
        </el-dialog>
        <div
          v-for="r in records"
          :key="r.id"
          class="row"
        >
          <strong>{{ schemes.find(s => s.id === r.schemeId)?.name ?? r.schemeId }} · 第 {{ r.attemptNo }} 次</strong>
          <span>{{ r.finishedAt ?? '答题中' }}　{{ r.score }}　{{ r.finishedAt ? r.passed ? '通过' : '未通过' : '' }}　{{ r.validTo }}</span>
        </div>
      </section>
      <section
        v-if="!training"
        class="inspection-panel"
      >
        <h2>{{ person ? '证书与保险' : '单位资质' }}</h2>
        <div
          v-for="r in data.credentials?.filter(r => (r.personId ?? '') === person)"
          :key="r.id"
          class="row"
        >
          <strong>{{ r.typeCode }}{{ r.critical ? ' · 关键' : '' }}</strong><span>{{ r.issuer }}　{{ r.validFrom }} 至 {{ r.validTo }}</span>
          <a
            v-if="r.fileId"
            :href="'/api/v1/file/files/'+r.fileId+'/content'"
          >查原件</a>
        </div>
        <form
          v-if="actions.includes('credential')"
          :key="person"
          class="inspection-grid"
          @submit.prevent="addCredential"
        >
          <label v-if="person">性质<select
            v-model="credential.kind"
            @change="credential.typeCode=''"
          ><option value="CERT">人员证书</option><option value="INSURANCE">保险</option></select></label>
          <label>类型<select
            v-model="credential.typeCode"
            required
          >
            <option
              v-for="t in credential.kind === 'COMPANY' ? options('COMPANY_CERT') : credential.kind === 'CERT' ? types : [{code:'WORK_INJURY',name:'工伤保险'},{code:'ACCIDENT',name:'意外伤害保险'}]"
              :key="t.code"
              :value="t.code"
            >{{ t.name }}</option>
          </select></label>
          <label>凭证编号<input
            v-model="credential.number"
            required
            autocomplete="off"
          ></label>
          <label>发证机构<input
            v-model="credential.issuer"
            required
          ></label>
          <label>起始日<input
            v-model="credential.validFrom"
            type="date"
            required
          ></label><label>截止日<input
            v-model="credential.validTo"
            type="date"
            required
          ></label>
          <label><input
            v-model="credential.critical"
            type="checkbox"
          > 关键资质</label>
          <input
            type="file"
            accept=".pdf,.png,.jpg"
            :required="!person"
            @change="proof=firstFile($event)"
          ><button>登记证照</button>
        </form>
      </section>
      <section
        v-if="!training"
        class="inspection-panel"
      >
        <h2>限制记录</h2>
        <div
          v-if="auth.can('contractor:blacklist:edit')"
          class="inspection-line"
        >
          <input
            v-model="reason"
            placeholder="列入或解除原因"
          ><label>截至（留空长期）<input
            v-model="end"
            type="date"
          ></label>
          <button
            v-if="actions.includes('blacklist')"
            :disabled="!reason.trim()"
            @click="act('blacklist',{reason,personId:person||undefined,untilOn:end||undefined})"
          >
            列入{{ person ? '个人' : '单位' }}黑名单
          </button>
        </div>
        <div
          v-for="r in data.restrictions?.filter(r => (r.personId ?? '') === person)"
          :key="r.id"
          class="row"
        >
          <strong>{{ r.reason }}</strong>{{ r.untilOn ?? '长期' }}　{{ r.liftReason }}
          <button
            v-if="r.availableActions?.includes('lift')"
            :disabled="!reason.trim()"
            @click="act('blacklist/'+r.id+'/actions/lift',{reason,personId:person||undefined},'')"
          >
            按原因解除
          </button>
        </div>
      </section>
      <section
        v-if="!training && !person"
        class="inspection-panel"
      >
        <h2>项目及年度评价</h2>
        <div
          v-for="(r,i) in data.evaluations"
          :key="i"
        >
          安全 {{ r.safety }}　质量 {{ r.quality }}　进度 {{ r.progress }}　{{ r.note }}
        </div>
        <form
          v-if="actions.includes('evaluate')"
          class="inspection-grid"
          @submit.prevent="act('evaluations',evaluation)"
        >
          <label>安全<input
            v-model.number="evaluation.safety"
            type="number"
            min="1"
            max="5"
            required
          ></label>
          <label>质量<input
            v-model.number="evaluation.quality"
            type="number"
            min="1"
            max="5"
            required
          ></label>
          <label>进度<input
            v-model.number="evaluation.progress"
            type="number"
            min="1"
            max="5"
            required
          ></label>
          <input
            v-model="evaluation.note"
            required
            placeholder="年度或项目与评价意见"
          ><button>保存评价</button>
        </form>
      </section>
    </template>
  </fieldset>
</template>
