<script setup lang="ts">
import { computed, reactive, ref } from "vue";
import { ctr, firstFile, useWork, write, type Models } from "../knowledge/work";
const { busy, message, error, lost, current, run } = useWork();
const code = ref("");
const point = ref("");
const area = ref("");
const anomaly = ref("");
const photo = ref<File>();
const snapshot = ref<Models["GateWindow"]>();
const pass = computed(() => snapshot.value?.badges?.[0]);
const goods = computed(() => snapshot.value?.materials?.[0]);
const lineValues = reactive<Record<string,{ qty: string; serial: string }>>({});
const labels: Record<string,string> = { IN: "确认进厂", OUT: "确认出厂", RETURN: "核对返厂", ANOMALY: "仅登记异常" };
const pending = ref<Models["GateWrite"]>();
function scan() {
  void run(async () => {
    snapshot.value = undefined;
    const result = await write<Models["GateWindow"]>(ctr + "gate/verify", { code: code.value.trim() });
    if (!current()) return;
    snapshot.value = result;
    area.value = "";
    photo.value = undefined;
    anomaly.value = "";
    for (const l of goods.value?.lines ?? []) if (l.id) lineValues[l.id] = { qty: "", serial: "" };
  });
}
function encode(file: File) {
  return new Promise<string>((resolve,reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(String(reader.result).split(",")[1] ?? "");
    reader.onerror = () => reject(reader.error);
    reader.readAsDataURL(file);
  });
}
function save(action: string) {
  void run(async () => {
    const item = pass.value ?? goods.value;
    if (!pending.value) {
      if (!item?.code || item.version == null || !point.value) throw new Error("请核实原码及岗亭。");
      pending.value = { operationId: crypto.randomUUID(), version: item.version, code: item.code,
        direction: action, gatePoint: point.value, locationId: area.value || undefined, occurredAt: new Date().toISOString(),
        lines: action === "ANOMALY" ? [] : (goods.value?.lines ?? []).flatMap(line => {
          const input = line.id && lineValues[line.id];
          return input && line.id && input.qty ? [{ lineId: line.id, quantity: Number(input.qty), serial: input.serial || undefined }] : [];
        }), anomaly: action === "ANOMALY" ? anomaly.value : undefined,
        photo: action === "ANOMALY" && photo.value ? await encode(photo.value) : undefined };
    }
    await write(ctr + "gate/record",pending.value);
    pending.value = undefined;
    snapshot.value = undefined;
    code.value = "";
  }, "服务器已记录本次核验。");
}
</script>
<template>
  <p role="alert">
    {{ error }}
  </p><p role="status">
    {{ message }}
  </p>
  <section v-if="!lost && current()">
    <form @submit.prevent="scan">
      <label>岗亭<input
        v-model.trim="point"
        required
      ></label>
      <label>扫描准入证或物资码<input
        v-model.trim="code"
        autocomplete="off"
        required
        @input="snapshot=undefined"
      ></label>
      <button :disabled="busy || !!pending">
        核验
      </button>
    </form>
    <p v-if="pending">
      回执尚未确认，不能据此放行。
      <button
        :disabled="busy"
        @click="save(pending.direction)"
      >
        按原号重试
      </button>
      <button
        :disabled="busy"
        @click="pending=undefined; snapshot=undefined"
      >
        重新核实原单
      </button>
    </p>
    <fieldset
      v-if="snapshot"
      :disabled="busy || !!pending"
    >
      <legend>核验时刻 {{ snapshot.cachedAt }} · {{ snapshot.manual ? "人工登记" : "闸机记录进出" }}</legend>
      <template v-if="pass">
        <img
          v-if="pass.photo"
          width="120"
          :src="'data:image/jpeg;base64,'+pass.photo"
          alt="核对本人"
        >
        <h2>{{ pass.name }} · {{ pass.company }}</h2>
        <strong v-if="pass.status !== 'VALID'">禁止入厂，请核对期限、培训与限制</strong>
        <p>{{ pass.number }} · {{ pass.validFrom }} 至 {{ pass.validTo }} · 陪同 {{ pass.escort || "未指定" }}</p>
        <p
          v-for="item of pass.items"
          :key="item.name"
        >
          {{ item.name }} {{ item.quantity }} {{ item.unit }}
        </p>
        <label>登记区域<select v-model="area"><option value="">选择实际区域</option><option
          v-for="z of pass.zones"
          :key="z.locationId"
          :value="z.locationId"
        >{{ z.name }}</option></select></label>
      </template>
      <template v-if="goods">
        <h2>{{ goods.number }} · {{ goods.company }}</h2>
        <p>{{ goods.reason }} {{ goods.workOrder }} {{ goods.accessories }}</p>
        <p>数量留空即不选该行。请核对实物号和附件。换机不得沿用原机记录。</p>
        <div
          v-for="l in goods.lines"
          :key="l.id"
        >
          <template v-if="l.id && lineValues[l.id]">
            <b>{{ l.name }} · {{ l.serial }}</b> 登记 {{ l.planned }}，入 {{ l.received }}，出 {{ l.outbound }}，余 {{ l.remaining }}，返 {{ l.returned }} {{ l.unit }}
            <label>本次数量<input
              v-model="lineValues[l.id]!.qty"
              type="number"
              min="0"
              step="0.0001"
            ></label>
            <label v-if="l.serial">实物号<input
              v-model.trim="lineValues[l.id]!.serial"
              autocomplete="off"
            ></label>
          </template>
        </div>
        <label>异常说明<input v-model.trim="anomaly"></label>
        <label>异常照片<input
          type="file"
          accept="image/jpeg"
          capture="environment"
          @change="photo=firstFile($event)"
        ></label>
      </template>
      <button
        v-for="act of (goods ?? pass)?.availableActions"
        :key="act"
        :disabled="!!pass && !area || (act==='ANOMALY' ? !photo || !anomaly : !!photo || !!anomaly)"
        @click="save(act)"
      >
        {{ labels[act] }}
      </button>
    </fieldset>
  </section>
</template>
