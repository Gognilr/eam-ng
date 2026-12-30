<script setup lang="ts">
import { onMounted, reactive, ref } from "vue";
import { ctr, read, write, textList, useWork, type Models } from "../knowledge/work";
import { useRoute } from "vue-router";
import GateLocation from "./GateLocation.vue";
const props = defineProps<{ entry: boolean; parent?: Models["EntryCard"]; link?: Models["EntryCard"] }>();
const emit = defineEmits<{ saved: [id: string]; cancel: [] }>();
const { busy, error, run, current } = useWork();
const companies = ref<Models["Company"][]>([]);
const employees = ref<Models["PersonOption"][]>([]);
const people = ref<Models["Person"][]>([]);
const picked = ref<string[]>([]);
const certs = reactive<Record<string,string>>({});
const locations = ref<Models["LocationRef"][]>([]);
const route = useRoute();
const source = props.parent?.input ?? props.link?.input;
const form = reactive({ company: source?.companyId ?? "", purpose: source?.purpose ?? "", type: source?.entryType ?? "CONSTRUCTION",
  start: "", end: props.parent?.validTo ?? "", escort: source?.escortId ?? "", kind: "GOODS", back: "", amount: "" });
const blank = () => ({ name: "", quantity: "", unit: "", serial: "", category: "TOOL", explosionProof: false });
const lines = ref(props.entry ? [] as ReturnType<typeof blank>[] : [blank()]);
const requestId = crypto.randomUUID();
async function companyChanged() {
  picked.value = [];
  people.value = [];
  if (form.company && props.entry) {
    const dossier = await read<Models["Dossier"]>(ctr + "companies/" + form.company);
    people.value = dossier.persons ?? [];
  }
}
onMounted(() => run(async () => {
  companies.value = await read(ctr + "companies");
  if (props.entry) employees.value = await read("/api/v1/org/persons/options");
  if (props.parent) locations.value = props.parent.zones?.map(z => ({ id: z.locationId, name: z.name })) ?? [];
  await companyChanged();
  const project = route.query.project;
  if (props.entry && !source && typeof project === "string" && /^[0-9a-f-]{36}$/i.test(project)) {
    const original = await read<Models["ProjectView"]>("/api/v1/project/projects/" + encodeURIComponent(project));
    if (route.query.project === project && !form.purpose && original.file?.number) {
      form.purpose = "项目 " + original.file.number + " 入厂";
    }
  }
}));
function submit() {
  void run(async () => {
    const shared = { operationId: requestId, companyId: form.company };
    const payload = props.entry ? {
      ...shared, purpose: form.purpose, parentId: props.parent?.id, entryType: form.type, validFrom: form.start,
      validTo: form.end, escortId: form.escort || undefined, locations: locations.value.map(n => n.id),
      persons: picked.value.map(personId => ({ personId, certificates: textList(certs[personId] ?? "") })),
      items: lines.value.map(l => ({ name: l.name, quantity: Number(l.quantity), unit: l.unit,
        category: l.category, explosionProof: l.explosionProof })),
    } : {
      ...shared, kind: form.kind, reason: form.purpose, entryId: props.link?.id, expectedBack: form.back || undefined,
      totalValue: form.amount ? Number(form.amount) : undefined,
      lines: lines.value.map(l => ({ name: l.name, quantity: Number(l.quantity), unit: l.unit, serial: l.serial.trim() || undefined })),
    };
    const receipt = await write<Models["GateReceipt"]>(ctr + (props.entry ? "entries" : "materials"), payload);
    if (current() && receipt.id) emit("saved",receipt.id);
  });
}
</script>
<template>
  <form @submit.prevent="submit">
    <fieldset :disabled="busy">
      <legend>{{ parent ? "补充人员" : entry ? "属地入厂申请" : "登记进出厂物资" }}</legend>
      <label>单位<select
        v-model="form.company"
        required
        :disabled="!!source"
        @change="run(companyChanged)"
      >
        <option value="">请选择</option>
        <option
          v-for="c of companies"
          :key="c.id"
          :value="c.id"
        >{{ c.name }} {{ c.admitted ? "" : "· 准入待核实" }}</option>
      </select></label>
      <label>事由<input
        v-model.trim="form.purpose"
        required
      ></label>
      <template v-if="entry">
        <label>类型<select
          v-model="form.type"
          :disabled="!!source"
        ><option value="CONSTRUCTION">施工作业</option><option value="SERVICE">技术服务</option><option value="INSPECTION">检验检测</option></select></label>
        <label>从<input
          v-model="form.start"
          required
          type="date"
        ></label>
        <label>至<input
          v-model="form.end"
          required
          type="date"
        ></label>
        <label>陪同人<select v-model="form.escort"><option value="">未指定</option><option
          v-for="p of employees"
          :key="p.id"
          :value="p.id"
        >{{ p.name }}</option></select></label>
        <GateLocation
          v-if="!parent"
          @pick="n => { if (!locations.some(l => l.id === n.id)) locations.push(n) }"
        />
        <div>
          目的地 <button
            v-for="(l,i) of locations"
            :key="l.id"
            type="button"
            @click="locations.splice(i,1)"
          >
            {{ l.name }} ×
          </button>
        </div>
        <p>跨属地请拆单。技术服务与检验检测须指定陪同人。</p>
        <div
          v-for="p of people"
          :key="p.id"
        >
          <label><input
            v-model="picked"
            type="checkbox"
            :value="p.id"
          >{{ p.name }} · {{ p.identityMask }}</label>
          <strong v-if="!p.evidence?.admitted || !p.evidence?.insured">资格或保险不符</strong>
          <span>已通过 {{ p.evidence?.passedLevels?.join("、") || "无当轮成绩" }} · 证书 {{ p.evidence?.certificates?.join("、") || "无" }}</span>
          <label v-if="p.id && picked.includes(p.id)">所需证书编码<input
            v-model="certs[p.id]"
            placeholder="多项用逗号隔开"
          ></label>
        </div>
      </template>
      <template v-else>
        <label>性质<select
          v-model="form.kind"
          :disabled="!!link"
          @change="form.back=''"
        >
          <option value="GOODS">外来物资带进带出</option><option value="LOAN">本厂借出</option>
          <option value="RETURN_GOODS">退货</option><option value="SCRAP">废旧物资</option><option value="OTHER">本厂其他财产</option>
        </select></label>
        <label v-if="form.kind==='LOAN'">预计返厂<input
          v-model="form.back"
          type="date"
          required
        ></label>
        <label v-if="form.kind!=='GOODS'">总价值<input
          v-model="form.amount"
          type="number"
          step="0.01"
          min="0"
        ></label>
        <p>外修从检修工单发起。出入登记只核实进出，机具能否作业须另行确认。</p>
      </template>
      <div
        v-for="(line,i) of lines"
        :key="i"
      >
        <label>名称<input
          v-model.trim="line.name"
          required
        ></label>
        <label>数量<input
          v-model="line.quantity"
          type="number"
          required
          min="0.0001"
          step="0.0001"
        ></label>
        <label>单位<input
          v-model.trim="line.unit"
          required
        ></label>
        <label v-if="!entry">逐台实物号<input
          v-model.trim="line.serial"
          placeholder="按台登记时每行一台"
        ></label>
        <template v-else>
          <select v-model="line.category">
            <option value="TOOL">
              工具
            </option><option value="CAMERA">
              摄录
            </option><option value="ELECTRONIC">
              电子设备
            </option><option value="OTHER">
              其他
            </option>
          </select>
          <label><input
            v-model="line.explosionProof"
            type="checkbox"
          >防爆</label>
        </template>
        <button
          type="button"
          @click="lines.splice(i,1)"
        >
          移除
        </button>
      </div>
      <button
        type="button"
        @click="lines.push(blank())"
      >
        添加{{ entry ? "携带物品" : "物资行" }}
      </button>
      <p v-if="entry && lines.length">
        摄录须加签。非防爆电子设备进入爆炸危险区域须核许可。成单时点待定，本申请只保留清单。
      </p>
      <button :disabled="entry ? !picked.length || !locations.length : !lines.length">
        保存登记
      </button>
    </fieldset>
    <p role="alert">
      {{ error }}
    </p><button
      type="button"
      @click="emit('cancel')"
    >
      返回
    </button>
  </form>
</template>
