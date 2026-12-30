<script setup lang="ts">
import { computed, onMounted, reactive, ref } from "vue";
import { useRoute, useRouter } from "vue-router";
import { localRegisteredRoute } from "@/app/router";
import { attach, firstFile, kb, org, read, useWork, write, type Models } from "./work";
import { videoPoster } from "./video-poster";
import TrainingDesk from "./TrainingDesk.vue";
const { auth, run, busy, error, message, lost, current } = useWork();
const router = useRouter();
const route = useRoute();
const tab = ref("资料库");
const tabs = computed(() => ["资料库", "我的阅读", "法规标准",
  ...(auth.can("knowledge:doc:edit") ? ["编制"] : []),
  ...(auth.can("knowledge:read:manage") ? ["宣贯统计"] : []),
  ...(auth.can("knowledge:question:edit") || auth.can("knowledge:training:edit") ? ["题库与内训"] : [])]);
const rows = ref<Models["Edition"][]>([]);
const original = ref<Models["Edition"]>();
const categories = ref<Models["Category"][]>([]);
const codes = reactive({ code: "", name: "", parentCode: "" });
const regulations = ref<Models["Regulation"][]>([]);
const reading = ref<Models["Assignment"][]>([]);
const reports = ref<Models["Progress"][]>([]);
const roles = ref<Models["RoleView"][]>([]);
const posts = ref<Models["OrgPostView"][]>([]);
const units = ref<Models["OrgUnitView"][]>([]);
const source = ref<File>();
const statuteFile = ref<File>();
const query = ref("");
const filter = ref("");
const replacement = ref("");
const form = reactive({ number: "", title: "", category: "", body: "", changeNote: "", effective: "", reviewDays: undefined as number | undefined,
  regulationId: "", equipmentId: "", classId: "", previousId: "" });
const regulation = reactive({ number: "", title: "", kind: "", issuer: "", effective: "", specialty: "" });
const audience = reactive({ everyone: false, orgId: "", postId: "", specialty: "", roleId: "" });
const due = ref("");
const mandatory = ref(true);
const helpRole = ref("");
const page = ref("");
const pages = computed(() => [...new Set([...router.getRoutes().map(r => String(r.name ?? "")).filter(Boolean),
  "app.inspection.execute", "app.knowledge.help", "app.contractor.exam", "app.maint.repair", "app.home", "app.verify", "app.hazard", "app.scan", "app.field"])]);
const actions = computed(() => original.value?.availableActions ?? []);
const shown = computed(() => rows.value.filter(d => (!filter.value || d.category === filter.value)
  && [d.title, d.number].join(" ").includes(query.value.trim())));
const state: Record<string,string> = { DRAFT: "草稿", PENDING_APPROVAL: "审批中", PUBLISHED: "生效", SCHEDULED: "待生效",
  ABOLISH_PENDING: "废止审批中", ABOLISHED: "已废止", SUPERSEDED: "已替代", CURRENT: "现行" };
async function reload() {
  const id = String(route.params.id ?? "");
  original.value = id ? await read<Models["Edition"]>(kb + "documents/" + id) : undefined;
  rows.value = await read(kb + "documents" + (original.value ? "?number=" + encodeURIComponent(original.value.number ?? "") : ""));
  categories.value = await read(kb + "categories");
  regulations.value = await read(kb + "regulations");
  reading.value = await read(kb + "my-reading");
  if (auth.can("knowledge:read:manage")) reports.value = await read(kb + "read-campaigns");
}
onMounted(() => run(async () => {
  await reload();
  if (auth.can("sys:org:view")) { posts.value = await read(org + "posts"); units.value = await read(org + "units"); }
  if (auth.can("sys:role:edit")) roles.value = await read("/api/v1/authz/roles");
}));
function target() {
  if (audience.everyone) return { everyone: true };
  return { everyone: false, orgId: audience.orgId || undefined, postId: audience.postId || undefined,
    specialty: audience.specialty || undefined, roleId: audience.roleId || undefined };
}
function revise() {
  const d = original.value;
  if (!d) return;
  Object.assign(form, { number: d.number, title: d.title, category: d.category, body: d.body, previousId: d.id,
    equipmentId: d.equipmentId, classId: d.classId, regulationId: d.regulationId, changeNote: "" });
  Object.assign(audience, d.audience);
  source.value = undefined;
  tab.value = "编制";
}
function create() {
  void run(async () => {
    const file = source.value;
    const poster = file?.name.toLowerCase().endsWith(".mp4") ? await videoPoster(file) : undefined;
    if (!current()) return;
    const fileId = await attach(file);
    if (!current()) return;
    const posterId = await attach(poster);
    if (!current()) return;
    const doc = await write<Models["Edition"]>(kb + "documents", { ...form, fileId, posterId, audience: target(),
      previousId: form.previousId || undefined, classId: form.classId || undefined, equipmentId: form.equipmentId || undefined,
      regulationId: form.regulationId || undefined, reviewDays: form.reviewDays || undefined });
    if (current()) await router.push("/knowledge/documents/" + doc.id);
  });
}
function change(url: string, body: unknown) {
  void run(async () => { await write(kb + url, body); await reload(); }, "已办理并重新读取原件");
}
function openReading(item: Models["Assignment"]) {
  void run(async () => {
    const path = localRegisteredRoute(item.route);
    if (!path) throw new Error("对应原件入口尚不可用");
    await write(kb + "read-campaigns/" + item.id + "/actions/open", {});
    if (current()) await router.push(path);
  });
}
function addRegulation() {
  void run(async () => {
    const fileId = await attach(statuteFile.value);
    if (!current()) return;
    await write(kb + "regulations", { ...regulation, fileId });
    await reload();
  }, "已登记，原标准保留");
}
</script>
<template>
  <header class="inspection-line">
    <router-link
      v-if="auth.can('knowledge:drawing:view')"
      to="/knowledge/drawings"
    >
      图纸与版本
    </router-link>
    <h1>资料与学习</h1>
    <span>知识问答已关闭，暂缓实施。可继续检索有权查看的资料。</span>
    <router-link
      v-if="original"
      to="/knowledge"
    >
      全部资料
    </router-link>
    <router-link
      v-if="localRegisteredRoute('/search')"
      to="/search"
    >
      全文检索与故障案例
    </router-link>
  </header>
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
    <nav class="inspection-line">
      <button
        v-for="item in tabs"
        :key="item"
        :aria-pressed="item === tab"
        @click="tab = item"
      >
        {{ item }}
      </button>
      <button @click="run(reload)">
        刷新
      </button>
    </nav>
    <article
      v-if="tab === '资料库' && original"
      class="inspection-panel"
    >
      <h2>{{ original.title }}</h2>
      <div>{{ original.number }} · 第 {{ original.revision }} 版 · {{ state[original.status ?? ''] }} · 生效日 {{ original.effective }} · 复审日 {{ original.reviewDue ?? '未设' }}</div>
      <pre>{{ original.body }}</pre><p>变更说明　{{ original.changeNote }}</p>
      <p v-if="original.regulationId">
        引用标准　{{ regulations.find(r => r.id === original?.regulationId)?.title }}
      </p>
      <video
        v-if="original.mime === 'video/mp4'"
        controls
        preload="metadata"
        :poster="original.posterId ? '/api/v1/file/files/' + original.posterId + '/content' : undefined"
        style="max-width:100%"
        :src="'/api/v1/file/files/' + original.fileId + '/content'"
      />
      <a
        v-if="original.fileId"
        :href="'/api/v1/file/files/' + original.fileId + '/content'"
      >下载本版原件</a>
      <div class="inspection-line">
        <button
          v-if="actions.includes('submit')"
          @click="change('documents/' + original.id + '/actions/submit',{version: original.version})"
        >
          提交发布审批
        </button>
        <button
          v-if="actions.includes('revise')"
          @click="revise"
        >
          以此版修订
        </button>
        <button
          v-if="actions.includes('review-confirm')"
          @click="change('documents/' + original.id + '/actions/review-confirm',{version: original.version})"
        >
          复审确认有效
        </button>
        <button
          v-if="actions.includes('abolish')"
          @click="change('documents/' + original.id + '/actions/abolish',{version: original.version})"
        >
          提交废止审批
        </button>
        <button
          v-if="actions.includes('campaign')"
          @click="tab = '宣贯统计'"
        >
          发起宣贯
        </button>
      </div>
      <div
        v-for="item in reading.filter(r => r.sourceId === original?.id)"
        :key="item.id"
      >
        <button
          v-if="item.availableActions?.includes('confirm')"
          @click="change('read-campaigns/' + item.id + '/actions/confirm',{})"
        >
          确认已阅读并理解
        </button>
        <span v-else-if="item.confirmedAt">确认时间 {{ item.confirmedAt }}</span>
      </div>
      <div
        v-if="actions.includes('bind')"
        class="inspection-line"
      >
        <label>页面编码 <input
          v-model="page"
          list="pages"
          placeholder="或 release.发布版本"
        ></label>
        <datalist id="pages">
          <option
            v-for="name in pages"
            :key="name"
          >
            {{ name }}
          </option>
        </datalist>
        <label>适用角色 <input
          v-model="helpRole"
          list="roles"
          placeholder="留空沿用发布范围"
        ></label>
        <button
          :disabled="!page"
          @click="change('help-topics',{ page,roleId:helpRole || undefined,documentId:original.id })"
        >
          绑定此版帮助
        </button>
        <button
          :disabled="!page"
          @click="change('help-topics',{ page,roleId:helpRole || undefined,documentId:original.id,disabled:true })"
        >
          停用这条绑定
        </button>
      </div>
    </article>
    <section
      v-if="tab === '资料库'"
      class="inspection-panel"
    >
      <h2>{{ original ? '同文号历史版本' : '当前可见资料' }}</h2>
      <div class="inspection-line">
        <input
          v-model="query"
          aria-label="标题或文号"
          placeholder="标题或文号"
        >
        <select
          v-model="filter"
          aria-label="文档分类"
        >
          <option value="">
            全部分类
          </option><option
            v-for="c in categories"
            :key="c.code"
            :value="c.code"
          >
            {{ c.name }}
          </option>
        </select>
      </div>
      <div
        v-for="d in shown"
        :key="d.id"
        class="row"
      >
        <router-link :to="'/knowledge/documents/' + d.id">
          {{ d.title }}
        </router-link><span>{{ d.number }} · 第 {{ d.revision }} 版</span><span>{{ state[d.status ?? ''] }}　{{ d.effective }}</span>
      </div>
      <p v-if="!shown.length">
        没有匹配的可见资料
      </p>
      <details v-if="auth.can('knowledge:config:edit')">
        <summary>新增分类</summary>
        <input
          v-model="codes.code"
          placeholder="英文编码"
        ><input
          v-model="codes.name"
          placeholder="名称"
        >
        <select v-model="codes.parentCode">
          <option value="">
            顶层
          </option><option
            v-for="c in categories"
            :key="c.code"
            :value="c.code"
          >
            {{ c.name }}
          </option>
        </select>
        <button @click="change('categories',{...codes,parentCode:codes.parentCode || undefined})">
          新增
        </button>
      </details>
    </section>
    <section
      v-if="tab === '我的阅读'"
      class="inspection-panel"
    >
      <p v-if="!reading.length">
        当前没有待读资料
      </p>
      <div
        v-for="r in reading"
        :key="r.id"
        class="row"
      >
        <strong>{{ r.title }}</strong><span>{{ r.mandatory ? '必须确认' : '选读' }} · 截止 {{ r.due }}</span>
        <button @click="openReading(r)">
          {{ r.confirmedAt ? '已确认，回看原件' : '阅读原件' }}
        </button>
        <button
          v-if="r.availableActions?.includes('confirm')"
          @click="change('read-campaigns/' + r.id + '/actions/confirm',{})"
        >
          确认已阅读并理解
        </button>
      </div>
    </section>
    <datalist id="roles">
      <option
        v-for="r in roles"
        :key="r.id"
        :value="r.id"
      >
        {{ r.name }}
      </option>
    </datalist>
    <div
      v-if="tab === '编制' || (tab === '宣贯统计' && actions.includes('campaign'))"
      class="inspection-panel"
    >
      <h2>{{ tab === '编制' ? '发布范围' : '宣贯对象' }}</h2>
      <label><input
        v-model="audience.everyone"
        type="checkbox"
      > 全员</label>
      <div
        v-if="!audience.everyone"
        class="inspection-grid"
      >
        <label>组织<input
          v-model="audience.orgId"
          list="units"
          placeholder="选择或输入组织编号"
        ></label>
        <datalist id="units">
          <option
            v-for="r in units"
            :key="r.id"
            :value="r.id"
          >
            {{ r.name }}
          </option>
        </datalist>
        <label>岗位<input
          v-model="audience.postId"
          list="posts"
          placeholder="岗位编号"
        ></label>
        <datalist id="posts">
          <option
            v-for="r in posts"
            :key="r.id"
            :value="r.id"
          >
            {{ r.name }}
          </option>
        </datalist>
        <label>专业编码<input v-model="audience.specialty"></label><label>角色<input
          v-model="audience.roleId"
          list="roles"
          placeholder="角色编号"
        ></label>
      </div>
      <p v-if="!audience.everyone">
        至少指定一项，满足其中任意一项即可。宣贯只向能读原件的人员投递。
      </p>
    </div>
    <form
      v-if="tab === '编制'"
      class="inspection-panel"
      @submit.prevent="create"
    >
      <div class="inspection-grid">
        <label>文号<input
          v-model="form.number"
          required
          :readonly="!!form.previousId"
        ></label>
        <label>分类<select
          v-model="form.category"
          required
          :disabled="!!form.previousId"
          @change="source=undefined"
        ><option
          v-for="c in categories"
          :key="c.code"
          :value="c.code"
        >{{ c.name }}</option></select></label>
        <label>标题<input
          v-model="form.title"
          required
        ></label>
        <label>生效日期<input
          v-model="form.effective"
          type="date"
          required
        ></label>
        <label>复审周期（天）<input
          v-model.number="form.reviewDays"
          type="number"
          min="1"
        ></label>
        <label>引用标准<select v-model="form.regulationId"><option value="">未关联</option><option
          v-for="r in regulations.filter(r=>r.status==='CURRENT')"
          :key="r.id"
          :value="r.id"
        >{{ r.title }}</option></select></label>
        <label>关联设备编号<input v-model="form.equipmentId"></label><label>关联设备子类编号<input v-model="form.classId"></label>
        <label>本版原件<input
          type="file"
          :accept="['COURSE','SYS_HELP'].includes(form.category) ? '.pdf,.doc,.docx,.mp4' : '.pdf,.doc,.docx'"
          @change="source=firstFile($event)"
        ></label>
        <p v-if="['COURSE','SYS_HELP'].includes(form.category)">
          短视频使用 H.264 编码的 MP4，最大 720p、2 分钟、30 MB。首帧将用作封面。
        </p>
      </div>
      <textarea
        v-model="form.body"
        rows="7"
        placeholder="正文或课件说明"
        required
      />
      <input
        v-model="form.changeNote"
        placeholder="变更说明"
        required
      >
      <button>保存本版原稿</button>
    </form>
    <section
      v-if="tab === '宣贯统计'"
      class="inspection-panel"
    >
      <div
        v-if="original && actions.includes('campaign')"
        class="inspection-line"
      >
        <strong>{{ original.title }}</strong><label>截止日期 <input
          v-model="due"
          type="date"
        ></label>
        <label><input
          v-model="mandatory"
          type="checkbox"
        > 必须确认</label>
        <button
          :disabled="!due"
          @click="change('read-campaigns',{sourceType:'KB_DOC',sourceId:original.id,audience:target(),due,mandatory})"
        >
          发送本版
        </button>
      </div>
      <p v-else>
        从已生效的资料原件发起宣贯。
      </p>
      <details
        v-for="r in reports"
        :key="r.id"
      >
        <summary>{{ r.title }} · 已确认 {{ r.confirmed }}/{{ r.total }}（{{ r.total ? Math.round((r.confirmed ?? 0) * 100 / r.total) : 0 }}%）</summary>
        <p
          v-for="(p,i) in r.pending"
          :key="i"
        >
          {{ units.find(u => u.id === p.orgId)?.name ?? p.orgId }}　{{ p.name }}
        </p>
      </details>
    </section>
    <section
      v-if="tab === '法规标准'"
      class="inspection-panel"
    >
      <form
        v-if="auth.can('knowledge:regulation:edit')"
        class="inspection-grid"
        @submit.prevent="addRegulation"
      >
        <input
          v-model="regulation.number"
          required
          placeholder="标准号"
        ><input
          v-model="regulation.title"
          required
          placeholder="名称"
        >
        <input
          v-model="regulation.kind"
          required
          placeholder="类别"
        ><input
          v-model="regulation.issuer"
          required
          placeholder="发布机构"
        >
        <label>实施日期<input
          v-model="regulation.effective"
          type="date"
          required
        ></label><input
          v-model="regulation.specialty"
          placeholder="适用专业"
        >
        <input
          type="file"
          accept=".pdf,.doc,.docx"
          @change="statuteFile=firstFile($event)"
        ><button>登记新标准</button>
        <label>替代为<select v-model="replacement"><option value="">选择新标准</option><option
          v-for="r in regulations.filter(r=>r.status==='CURRENT')"
          :key="r.id"
          :value="r.id"
        >{{ r.number }} {{ r.title }}</option></select></label>
      </form>
      <div
        v-for="r in regulations"
        :key="r.id"
        class="row"
      >
        <strong>{{ r.number }}　{{ r.title }}</strong><span>{{ r.specialty }}　{{ r.issuer }}　{{ r.effective }}　{{ state[r.status ?? ''] }}</span>
        <a
          v-if="r.fileId"
          :href="'/api/v1/file/files/'+r.fileId+'/content'"
        >原文</a>
        <span v-if="r.replacement">新标准 {{ regulations.find(next => next.id === r.replacement)?.number }}</span>
        <button
          v-if="r.availableActions?.includes('supersede')"
          :disabled="!replacement || replacement===r.id"
          @click="change('regulations/'+r.id+'/actions/supersede',{version:r.version,replacement})"
        >
          替代此标准
        </button>
        <button
          v-if="r.availableActions?.includes('abolish')"
          @click="change('regulations/'+r.id+'/actions/abolish',{version:r.version})"
        >
          废止
        </button>
      </div>
    </section>
    <TrainingDesk v-if="tab === '题库与内训'" />
  </fieldset>
</template>
