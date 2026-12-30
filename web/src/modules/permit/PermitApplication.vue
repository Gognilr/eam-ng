<script setup lang="ts">
import { computed, ref, reactive, onMounted } from "vue";
import { errorMessage } from "@/api/problem";
import { get, post, operation, label, localTime, type Model } from "./permit";
import { useAuthStore } from "@/app/stores/auth";

const props = defineProps<{ mode: string; order: string; source?: Model["PermitFile"] }>();
const emit = defineEmits<{ saved: [id: string] }>();
const auth = useAuthStore(), key = operation(), error = ref(""), busy = ref(false);
const policy = ref<Model["PermitPolicy"]>({}), docs = ref<Model["EnergyView"][]>([]);
const base = structuredClone(JSON.parse(JSON.stringify(props.source?.plan ?? {}))) as Model["PermitPlan"];
const plan = reactive({ ...base, mode: props.mode, order: props.order || base.order, previous: props.source?.id,
  choices: {} as Record<string, string>, reasons: {} as Record<string, string>, urgency: "NORMAL",
  jha: base.jha ?? [{}] as Model["PermitRisk"][], people: base.people ?? [] as Model["PermitPerson"][],
  machines: base.machines ?? [] as Model["PermitMachine"][], gases: base.gases ?? [] as Model["GasPlan"][],
  points: [] as Model["PermitPoint"][], documents: [] as string[],
});
const selected = reactive<Record<string, {type: string; grade: string; fields: Record<string, string>}>>({});
for (const w of base.works ?? []) if (w.type) selected[w.type] = { type:w.type, grade:w.grade ?? "", fields:w.fields ?? {} };
const start = ref(""), end = ref(""), shift = ref("");
const types = computed(() => Object.keys(policy.value.fields ?? {}));
const measures = computed(() => [...new Set([
  ...Object.keys(selected).flatMap(type => [...(policy.value.measures?.COMMON ?? []),
    ...(policy.value.measures?.[type] ?? [])].map(item => type+"/"+item)),
  ...plan.jha.flatMap(v => v.control ? ["JHA/"+v.control] : []),
])]);
const roles = ["LEADER","GUARD","WORKER","TESTER","WELDER","CLIMBER","DRIVER","SIGNAL","ELECTRICIAN"];
function toggle(type: string) {
  if (selected[type]) delete selected[type];
  else selected[type] = { type, grade:"", fields:{} };
}
async function loadDocs(){
  if (auth.can("specialty:energy:view")) docs.value = await get<Model["EnergyView"][]>("specialty/energy");
}
onMounted(async () => {
  try { policy.value = await get<Model["PermitPolicy"]>("permits/policy"); await loadDocs(); }
  catch(e){ error.value = errorMessage(e); }
});
async function submit() {
  if (busy.value) return;
  busy.value = true; error.value = "";
  try {
    if (!Object.keys(selected).length) throw new Error("至少勾选一种作业");
    const data = { ...plan, works:Object.values(selected), start:localTime(start.value), end:localTime(end.value),
      shiftEnd:localTime(shift.value), choices:Object.fromEntries(measures.value.map(v=>[v,plan.choices[v]])),
      reasons:Object.fromEntries(measures.value.filter(v=>plan.choices[v]==="NO").map(v=>[v,plan.reasons[v]])) };
    const view = await post<Model["PermitView"]>("permits", { operation:key(data), plan:data });
    if (view.file?.id) emit("saved",view.file.id);
  } catch (e) { error.value = errorMessage(e); }
  finally { busy.value = false; }
}
</script>

<template>
  <form @submit.prevent="submit">
    <fieldset class="fields">
      <legend>{{ label(mode) }} · 申请与计划</legend>
      <label>原工单标识<input
        v-model.trim="plan.order"
        required
      ></label>
      <label>作业任务<input
        v-model.trim="plan.task"
        required
      ></label>
      <label>装置和隔离范围<input
        v-model.trim="plan.scope"
        required
      ></label>
      <label>项目标识（适用时）<input v-model.trim="plan.project"></label>
      <label>批准方案依据<input
        v-model.trim="plan.scheme"
        required
      ></label>
      <label>应急措施<input
        v-model.trim="plan.emergency"
        required
      ></label>
      <label>相关方告知<input
        v-model.trim="plan.notice"
        required
      ></label>
      <label v-if="mode!=='INTERNAL'">外部原票或免办清单编号<input
        v-model.trim="plan.external"
        required
      ></label>
      <label>预约<select v-model="plan.urgency"><option value="NORMAL">常规</option><option value="URGENT">紧急</option></select></label>
      <label>计划开始（北京时间）<input
        v-model="start"
        type="datetime-local"
        required
      ></label>
      <label>计划结束<input
        v-model="end"
        type="datetime-local"
        required
      ></label>
      <label>当班截止<input
        v-model="shift"
        type="datetime-local"
        required
      ></label>
    </fieldset>
    <fieldset>
      <legend>同一综合票勾选全部适用类型</legend>
      <nav>
        <label
          v-for="type in types"
          :key="type"
        ><input
          type="checkbox"
          :checked="!!selected[type]"
          @change="toggle(type)"
        >{{ label(type) }}</label>
      </nav>
      <div
        v-for="w in selected"
        :key="w.type"
        class="row"
      >
        <label>{{ label(w.type) }}<select
          v-model="w.grade"
          required
        >
          <option value="">选择级别或动作</option>
          <option
            v-for="code in Object.keys(policy.tiers ?? {}).filter(k=>k.startsWith(w.type+'.'))"
            :key="code"
            :value="code.split('.')[1]"
          >
            {{ label(code.split('.')[1]) }} · {{ label(policy.tiers?.[code]) }}</option>
        </select></label>
        <label
          v-for="field in policy.fields?.[w.type]"
          :key="field"
        >{{ field }}
          <select
            v-if="field==='系统'"
            v-model="w.fields[field]"
            required
          ><option>系统内</option><option>系统外</option><option>外壁</option></select>
          <input
            v-else
            v-model.trim="w.fields[field]"
            :placeholder="field==='质量'?'吨':field==='高度'?'米':''"
            required
          >
        </label>
      </div>
      <div
        v-if="selected.OPEN && ['INSERT','REMOVE'].includes(selected.OPEN.grade)"
        class="line"
      >
        <label>单块盲板标识<input
          v-model.trim="plan.blind"
          required
        ></label><label>位置图编号<input
          v-model.trim="plan.drawing"
          required
        ></label>
      </div>
    </fieldset>
    <fieldset>
      <legend>现场作业危害分析（JHA）</legend>
      <button
        v-for="risk in policy.risks"
        :key="risk.step"
        type="button"
        @click="plan.jha.push({...risk})"
      >
        引用 {{ risk.step }}
      </button>
      <div
        v-for="(v,i) in plan.jha"
        :key="i"
        class="row"
      >
        <input
          v-model.trim="v.step"
          placeholder="作业步骤"
          required
        ><input
          v-model.trim="v.hazard"
          placeholder="危险因素"
          required
        >
        <input
          v-model.trim="v.consequence"
          placeholder="后果"
          required
        ><input
          v-model.trim="v.control"
          placeholder="控制措施"
          required
        >
        <button
          type="button"
          :disabled="plan.jha.length===1"
          @click="plan.jha.splice(i,1)"
        >
          移除
        </button>
      </div>
      <button
        type="button"
        @click="plan.jha.push({})"
      >
        添加作业步骤
      </button>
    </fieldset>
    <template v-if="mode==='INTERNAL'">
      <fieldset>
        <legend>逐项措施</legend>
        <div
          v-for="item in measures"
          :key="item"
          class="line"
        >
          {{ label(item.split('/')[0]) }} · {{ item.substring(item.indexOf('/')+1) }}
          <label><input
            v-model="plan.choices[item]"
            type="radio"
            :name="item"
            value="YES"
            required
          >适用</label>
          <label v-if="!item.startsWith('JHA/')"><input
            v-model="plan.choices[item]"
            type="radio"
            :name="item"
            value="NO"
          >不适用</label>
          <input
            v-if="plan.choices[item]==='NO'"
            v-model.trim="plan.reasons[item]"
            placeholder="不适用依据"
            required
          >
        </div>
      </fieldset>
      <fieldset>
        <legend>人员与准用机具</legend>
        <div
          v-for="(v,i) in plan.people"
          :key="i"
          class="row"
        >
          <select
            v-model="v.role"
            required
          >
            <option
              v-for="r in roles"
              :key="r"
              :value="r"
            >
              {{ label(r) }}
            </option>
          </select>
          <input
            v-model.trim="v.person"
            placeholder="人员标识"
            required
          ><input
            v-model.trim="v.company"
            placeholder="承包商单位标识（外来）"
          >
          <button
            type="button"
            @click="plan.people.splice(i,1)"
          >
            移除
          </button>
        </div>
        <button
          type="button"
          @click="plan.people.push({})"
        >
          添加人员岗位
        </button>
        <div
          v-for="(v,i) in plan.machines"
          :key="i"
          class="row"
        >
          <input
            v-model.trim="v.serial"
            placeholder="设备编码 / 实收序列号"
            required
          ><input
            v-model.trim="v.operator"
            placeholder="操作人标识"
            required
          >
          <input
            v-model.trim="v.asset"
            placeholder="在册机具标识"
          >
          <template v-if="!v.asset">
            <input
              v-model.trim="v.company"
              placeholder="外来单位"
              required
            ><input
              v-model.trim="v.pass"
              placeholder="物资单标识"
              required
            >
            <input
              v-model.trim="v.line"
              placeholder="实收行标识"
              required
            >
          </template>
          <button
            type="button"
            @click="plan.machines.splice(i,1)"
          >
            移除
          </button>
        </div>
        <button
          type="button"
          @click="plan.machines.push({})"
        >
          申报机具
        </button>
      </fieldset>
      <fieldset>
        <legend>专业原件与隔离方案</legend>
        <nav>
          <RouterLink
            target="_blank"
            :to="{path:'/specialty/energy',query:{order:plan.order}}"
          >
            发起专业联系单
          </RouterLink>
          <button
            type="button"
            @click="loadDocs"
          >
            重新读取联系单
          </button>
          <label>集体锁箱<input
            v-model.trim="plan.box"
            :required="!!plan.points.length"
          ></label>
        </nav>
        <div
          v-for="{file} in docs"
          :key="file?.id"
          class="row"
        >
          <label><input
                   v-model="plan.documents"
                   type="checkbox"
                   :value="file?.id"
                 >
            {{ label(file?.plan?.kind) }}　{{ file?.number }}　{{ file?.plan?.point }} · {{ label(file?.status) }}</label>
        </div>
        <button
          v-for="point in policy.templates"
          :key="point.point"
          type="button"
          @click="plan.points.push({...point})"
        >
          引用标准点 {{ point.point }}
        </button>
        <div
          v-for="(v,i) in plan.points"
          :key="i"
          class="row"
        >
          <select
            v-model="v.kind"
            required
          >
            <option
              v-for="k in ['POWER','INTERLOCK','VALVE','TEMP','OTHER']"
              :key="k"
              :value="k"
            >
              {{ label(k) }}
            </option>
          </select>
          <input
            v-model.trim="v.point"
            placeholder="点位编号"
            required
          ><input
            v-model.trim="v.circuit"
            placeholder="回路"
          >
          <input
            v-model.trim="v.method"
            placeholder="隔离方式"
            required
          ><input
            v-model.trim="v.verify"
            placeholder="验证方法"
            required
          >
          <select
            v-model="v.document"
            :required="v.kind==='POWER'"
          >
            <option :value="undefined">
              无关联单
            </option>
            <option
              v-for="doc in docs.filter(d=>d.file?.id && plan.documents.includes(d.file.id))"
              :key="doc.file?.id"
              :value="doc.file?.id"
            >
              {{ doc.file?.number }}
            </option>
          </select>
          <button
            type="button"
            @click="plan.points.splice(i,1)"
          >
            移除
          </button>
        </div>
        <button
          type="button"
          @click="plan.points.push({})"
        >
          增加隔离点
        </button>
      </fieldset>
      <fieldset>
        <legend>逐测点检测计划</legend>
        <div
          v-for="(v,i) in plan.gases"
          :key="i"
          class="row"
        >
          <select
            v-model="v.type"
            required
          >
            <option
              v-for="w in selected"
              :key="w.type"
              :value="w.type"
            >
              {{ label(w.type) }}
            </option>
          </select>
          <input
            v-model.trim="v.point"
            placeholder="测点"
            required
          ><input
            v-model.trim="v.medium"
            placeholder="介质"
            required
          >
          <input
            v-model.trim="v.item"
            list="gas-items"
            placeholder="项目代码"
            required
          >
          <input
            v-model.trim="v.unit"
            placeholder="单位，如 VOL%"
            required
          >
          <input
            v-model.number="v.low"
            type="number"
            step="any"
            placeholder="下限"
          ><input
            v-model.number="v.high"
            type="number"
            step="any"
            placeholder="上限"
            required
          >
          <input
            v-model.number="v.minutes"
            type="number"
            min="1"
            placeholder="开工前有效分钟"
            required
          >
          <input
            v-model.number="v.interval"
            type="number"
            min="1"
            placeholder="记录间隔（分钟）"
          >
          <button
            type="button"
            @click="plan.gases.splice(i,1)"
          >
            移除
          </button>
        </div>
        <datalist id="gas-items">
          <option value="FUEL">
            可燃气体
          </option><option value="O2">
            氧气
          </option><option value="H2S">
            硫化氢
          </option>
        </datalist>
        <button
          type="button"
          @click="plan.gases.push({})"
        >
          增加检测项目
        </button>
      </fieldset>
    </template>
    <p
      v-if="error"
      role="alert"
      class="warn"
    >
      {{ error }}
    </p>
    <nav>
      <button
        class="primary"
        :disabled="busy"
      >
        保存并取新号
      </button>须在受控终端签认，计划时间和勾选类型不会自动授予开工许可。
    </nav>
  </form>
</template>
