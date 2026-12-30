<script setup lang="ts">
import { computed, ref } from "vue";
import type { components } from "@/api/generated/schema";
import { kinds } from "./professional";
type Plan=components["schemas"]["SpecPlan"];
const props=defineProps<{choices:string[]}>();
const emit=defineEmits<{save:[plan:Plan], cancel:[]}>();
const plan=ref<Plan>({});
const k=computed(()=>plan.value.kind??"");
const checklist=ref("");
function submit(){
  const p={...plan.value};
  if(p.kind==="INTERLOCK") p.checklist=checklist.value.split(/\r?\n/).map(v=>v.trim()).filter(Boolean);
  if(p.kind==="WELD") p.code=p.line+"-"+p.sequence;
  emit("save",p);
}
function choose(event:Event){
  const kind=(event.target as HTMLSelectElement).value;
  plan.value={kind,...(kind==="LDAR"?{unit:"ppm"}:{}),...(["ELEC","LIGHTNING","UPS"].includes(kind)?{standards:[{}]}:{})};
  checklist.value="";
}
</script>
<template>
  <form
    class="inputs"
    @submit.prevent="submit"
  >
    <h2>登记专业对象</h2>
    <label>专业<select
      required
      :value="k"
      @change="choose"
    ><option value="">请选择</option>
      <option
        v-for="type in props.choices"
        :key="type"
        :value="type"
      >{{ kinds[type] }}</option></select></label>
    <template v-if="k">
      <label>实物编号 ID<input
        v-model.trim="plan.equipment"
        required
      ></label>
      <label>责任组织 ID<input
        v-model.trim="plan.responsible"
        required
      ></label>
      <label v-if="k!=='WELD'">对象编号<input
        v-model.trim="plan.code"
        required
        maxlength="80"
      ></label>
      <label>部位或位号<input
        v-model.trim="plan.part"
        required
      ></label>
      <label>建档与判定依据<input
        v-model.trim="plan.basis"
        required
      ></label>
      <template v-if="!['RELAY','WELD','NDT'].includes(k)">
        <label>首检日期<input
          v-model="plan.due"
          required
          type="date"
        ></label>
        <label>检测周期（月）<input
          v-model.number="plan.months"
          required
          type="number"
          min="1"
        ></label>
        <label>外委单位（自做留空）<input v-model.trim="plan.agency"></label>
      </template>
      <label v-if="k==='LIGHTNING'">场所类别及危险区域<input
        v-model.trim="plan.area"
        required
      ></label>
      <section v-if="plan.standards && !(k==='ELEC' && plan.agency)">
        <h3>试验项目及合格范围</h3>
        <div
          v-for="(item,i) in plan.standards"
          :key="i"
          class="line"
        >
          <input
            v-model.trim="item.item"
            required
            placeholder="项目"
            aria-label="项目"
          >
          <input
            v-model.trim="item.unit"
            required
            placeholder="单位"
            aria-label="单位"
          >
          <input
            v-model.number="item.low"
            :required="item.high==null"
            type="number"
            step="any"
            placeholder="下限"
            aria-label="下限"
          >
          <input
            v-model.number="item.high"
            :required="item.low==null"
            type="number"
            step="any"
            placeholder="上限"
            aria-label="上限"
          >
          <button
            v-if="plan.standards.length>1"
            type="button"
            @click="plan.standards.splice(i,1)"
          >
            移除
          </button>
        </div>
        <button
          type="button"
          @click="plan.standards.push({})"
        >
          增加试验项
        </button>
      </section>
      <label v-if="k==='RELAY'">电压等级<input
        v-model.trim="plan.voltage"
        required
      ></label>
      <template v-if="k==='INTERLOCK'">
        <label>系统<input
          v-model.trim="plan.system"
          required
        ></label><label>级别<input
          v-model.trim="plan.grade"
          required
        ></label>
        <label>逻辑<input
          v-model.trim="plan.logic"
          required
        ></label><label>动作结果<input
          v-model.trim="plan.effect"
          required
        ></label>
        <label>SIL 等级<input v-model.trim="plan.sil"></label><label>既有定值及单位<input
          v-model.trim="plan.initial"
          required
        ></label>
        <label>要求投用<select
          v-model="plan.required"
          required
        ><option :value="true">是</option><option :value="false">否</option></select></label>
        <label>涉及 SIS<select
          v-model="plan.sis"
          required
        ><option :value="true">是</option><option :value="false">否</option></select></label>
        <label>试验检查表（每行一项）<textarea
          v-model="checklist"
          rows="4"
          required
        /></label>
      </template>
      <template v-if="k==='TML'">
        <label>区段<input
          v-model.trim="plan.segment"
          required
        ></label>
        <label>区域<select
          v-model="plan.area"
          required
        ><option value="COKE_DRUM">焦炭塔</option><option value="REACTOR">加氢反应流出物</option>
          <option value="TOP">分馏塔顶</option><option value="OTHER">其他</option></select></label>
        <label>投用日期<input
          v-model="plan.baseline"
          type="date"
          required
        ></label>
        <label>原始厚度<input
          v-model.number="plan.original"
          type="number"
          step="any"
          required
        ></label>
        <label>最小允许厚度<input
          v-model.number="plan.minimum"
          type="number"
          step="any"
          required
        ></label>
      </template>
      <label v-if="k==='TML'||k==='RAD'">{{ k==='RAD'?'活度':'厚度' }}单位<input
        v-model.trim="plan.unit"
        required
      ></label>
      <label v-if="k==='TML'||k==='WELD'">{{ k==='TML'?'测厚':'焊接' }}方法<input
        v-model.trim="plan.method"
        required
      ></label>
      <template v-if="k==='LDAR'">
        <label>密封点类型<input
          v-model.trim="plan.component"
          required
        ></label>
        <label>介质<select
          v-model="plan.medium"
          required
        ><option value="VOC">气态 VOCs 或挥发性有机液体</option><option value="OTHER">其他</option></select></label>
        <label>适用地区<select
          v-model="plan.region"
          required
        ><option value="KEY">重点地区</option><option value="GENERAL">一般地区</option></select></label>
        <label>现场可达<select
          v-model="plan.accessible"
          required
        ><option :value="true">是</option><option :value="false">否</option></select></label>
      </template>
      <template v-if="k==='RAD'">
        <p>请先在检验与计量登记同一实物、源编号和安装位置。</p>
        <label>核素<input
          v-model.trim="plan.isotope"
          required
        ></label><label>源类别<input
          v-model.trim="plan.category"
          required
        ></label>
        <label>生产厂家<input
          v-model.trim="plan.maker"
          required
        ></label><label>出厂日期<input
          v-model="plan.baseline"
          type="date"
          required
        ></label>
        <label>出厂活度<input
          v-model.number="plan.activity"
          type="number"
          step="any"
          required
        ></label>
      </template>
      <template v-if="k==='WELD'">
        <label>管线号<input
          v-model.trim="plan.line"
          required
        ></label><label>顺序号<input
          v-model.trim="plan.sequence"
          required
        ></label>
        <label>规格<input
          v-model.trim="plan.size"
          required
        ></label><label>材质<input
          v-model.trim="plan.material"
          required
        ></label>
        <label>合格项目资格编码<input
          v-model.trim="plan.projectQualification"
          placeholder="核准的焊接项目编码"
          required
        ></label>
        <label>需要热处理<select
          v-model="plan.heatRequired"
          required
        ><option :value="true">是</option><option :value="false">否</option></select></label>
      </template>
    </template>
    <footer>
      <button
        class="primary"
        :disabled="!k"
      >
        登记
      </button><button
        type="button"
        @click="emit('cancel')"
      >
        取消
      </button>
    </footer>
  </form>
</template>
