<script setup lang="ts">
import { computed } from "vue";
import { label, stamp, type Model } from "./permit";
const props = defineProps<{ view: Model["PermitView"] }>();
const f = computed(() => props.view.file!);
const plan = computed(() => f.value.plan!);
const logs = computed(() => f.value.history ?? []);
const readings = computed(() => f.value.readings ?? []);
const copies = computed(() => f.value.policy?.copies ?? []);
const blocks = computed(() => {
  const data = [
    ...plan.value.works?.map(w => label(w.type)+" "+Object.entries(w.fields ?? {}).map(([k,v])=>k+" "+v).join("　")) ?? [],
    ...plan.value.jha?.map(v=>[v.step,v.hazard,v.consequence,v.control].join(" / ")) ?? [],
    ...Object.entries(plan.value.choices ?? {}).map(([k,v])=>k+" "+(v==="YES"?"适用":"不适用 "+plan.value.reasons?.[k])),
    ...plan.value.points?.map(p=>[p.point,p.circuit,p.method,p.verify].join("　")) ?? [],
    ...props.view.links?.map(v=>[label(v.kind),v.number,label(v.state)].join("　")) ?? [],
    ...plan.value.machines?.map(v=>[v.serial,v.operator].join("　")) ?? [],
  ];
  return data.flatMap(t => t.match(/[\s\S]{1,52}/gu) ?? []);
});
const journal = computed(() => logs.value.flatMap(e =>
  [stamp(e.at),label(e.action),e.input?.target,e.input?.note,label(e.result),e.signature].join(" ").match(/[\s\S]{1,60}/gu) ?? []));
const pages = computed(() => Math.max(1,Math.ceil(readings.value.length/28),Math.ceil(blocks.value.length/16),
  Math.ceil(journal.value.length/32), Math.ceil((f.value.shift ?? 0)/7)));
const shifts = (page:number) => Array.from({length:7},(_,n)=>(page-1)*7+n+1);
function entries(page:number,actions:string[]){
  return logs.value.filter(e=>actions.includes(e.action ?? "")).slice((page-1)*7,page*7);
}
function shiftLog(n:number,actions:string[]){
  return logs.value.filter(e=>e.shift===n&&actions.includes(e.action ?? ""))
    .map(e=>label(e.action)+" "+(e.field ?? e.person)?.slice(-8)+" "+stamp(e.at)).join("　");
}
function gas(index:number) {
  const row=readings.value[index];
  return { row, point:plan.value.gases?.[row?.sample?.index ?? -1] };
}
const group = (page:number,index:number) => Array.from({length:14},(_,i)=>(page-1)*28+index*14+i);
</script>
<template>
  <div class="paper-roll">
    <template
      v-for="(copy,c) in copies"
      :key="copy"
    >
      <article
        v-for="page in pages"
        v-show="c===0"
        :key="page"
        class="paper"
      >
        <div class="paper-heading">
          <strong>{{ f.number }}</strong><b>{{ f.policy?.heading }}</b>
          <span>{{ copy }}联 · {{ page===1?"首页":"同号续页" }} {{ page }}/{{ pages }}　版本 {{ f.version }}</span>
        </div>
        <div class="columns">
          <section>
            <div class="box">
              <h4 class="yellow">
                作业许可申请
              </h4><div class="body">
                <img
                  class="qr"
                  :src="'data:image/png;base64,'+view.qr"
                  alt="扫码仅查实时状态"
                >
                <p>{{ plan.task }}　{{ f.equipmentName }}　{{ f.locationName }}　{{ plan.scope }}</p>
                <p>申请人 {{ f.applicant }}　作业人数 {{ f.roster?.length }}　取号 {{ stamp(f.created) }}</p>
                <p>计划 {{ stamp(plan.start) }} 至 {{ stamp(plan.end) }}　最早截止 {{ stamp(f.deadline) }}</p>
                <p>方案 {{ plan.scheme }}　应急 {{ plan.emergency }}　告知 {{ plan.notice }}</p>
                <p>JHA {{ f.number }}/JHA　{{ plan.drawing }} {{ plan.blind }}</p>
              </div>
            </div>
            <div class="box">
              <h4 class="orange">
                类型
              </h4><div class="body">
                <p>
                  {{ label(f.tier) }}　<span
                    v-for="(p,i) in f.parts"
                    :key="p.type"
                  >☑ {{ i+1 }} {{ label(p.type) }} {{ label(p.grade) }} 至 {{ stamp(p.until) }}　</span>
                </p>
              </div>
            </div>
            <div class="box">
              <h4 class="orange">
                分项与措施
              </h4><div class="body measures">
                <div
                  v-for="(item,i) in blocks.slice((page-1)*16,page*16)"
                  :key="i"
                >
                  {{ item }}
                </div>
              </div>
            </div>
            <div class="box">
              <h4>作业许可签发</h4><div class="body">
                <p
                  v-for="e in entries(page,['issue'])"
                  :key="e.signature"
                >
                  {{ label(e.input?.target) }}　{{ stamp(e.at) }}　签认 {{ e.signature }}
                </p>
                <p>办理状态　{{ label(f.status) }}　{{ view.warnings?.join("　") }}</p>
              </div>
            </div>
            <div class="box">
              <h4 class="orange">
                气体检测与监测
              </h4><div class="body">
                <table
                  v-for="g in [0,1]"
                  :key="g"
                >
                  <thead>
                    <tr>
                      <th>检测序号</th><th
                        v-for="n in group(page,g)"
                        :key="n"
                      >
                        {{ n+1 }}
                      </th>
                    </tr>
                  </thead>
                  <tbody>
                    <tr>
                      <th>测点 / 介质</th><td
                        v-for="n in group(page,g)"
                        :key="n"
                      >
                        {{ gas(n).point?.point }} {{ gas(n).point?.medium }}
                      </td>
                    </tr>
                    <tr>
                      <th>检测项目</th><td
                        v-for="n in group(page,g)"
                        :key="n"
                      >
                        {{ gas(n).point?.item }}
                      </td>
                    </tr>
                    <tr>
                      <th>原始读数</th><td
                        v-for="n in group(page,g)"
                        :key="n"
                      >
                        {{ gas(n).row?.sample?.reading }} {{ gas(n).row?.sample?.unit }}
                      </td>
                    </tr>
                    <tr>
                      <th>取样时间</th><td
                        v-for="n in group(page,g)"
                        :key="n"
                      >
                        {{ gas(n).row?stamp(gas(n).row?.sample?.taken):"" }}
                      </td>
                    </tr>
                    <tr>
                      <th>检测人 / 结果</th><td
                        v-for="n in group(page,g)"
                        :key="n"
                      >
                        {{ gas(n).row?.tester?.slice(-6) }} {{ gas(n).row?(gas(n).row?.valid?"合格":"无效"):"" }}
                      </td>
                    </tr>
                  </tbody>
                </table>
              </div>
            </div>
          </section>
          <section>
            <div class="box">
              <h4>交接与续签</h4><div class="body">
                <table>
                  <tbody>
                    <tr
                      v-for="n in shifts(page)"
                      :key="n"
                    >
                      <th>第 {{ n }} 班</th><td>{{ shiftLog(n,["handover","unfinished","interrupt"]) }}</td>
                    </tr>
                  </tbody>
                </table>
                <p>交接限原有效期内，超过任一必需时限停止整项作业。</p>
              </div>
            </div>
            <div class="box">
              <h4>逐日交底</h4><div class="body">
                <p>{{ f.policy?.clauses?.commit?.join("　") }}</p>
                <table>
                  <tbody>
                    <tr>
                      <td
                        v-for="n in shifts(page)"
                        :key="n"
                        class="brief"
                      >
                        {{ shiftLog(n,["leader","supervisor","brief"]) }}
                      </td>
                    </tr>
                  </tbody>
                </table>
              </div>
            </div>
            <div class="box">
              <h4 class="orange">
                开工确认
              </h4><div class="body">
                <table>
                  <tbody>
                    <tr>
                      <td
                        v-for="n in shifts(page)"
                        :key="n"
                        class="start"
                      >
                        {{ shiftLog(n,["start","resume"]) }}
                      </td>
                    </tr>
                  </tbody>
                </table>
              </div>
            </div>
            <div class="box">
              <h4>关闭与取消</h4><div class="body">
                <p
                  v-for="e in entries(page,['clear','accept','cancel','close','authorize','released'])"
                  :key="e.signature"
                >
                  {{ label(e.action) }} {{ stamp(e.at) }}　{{ e.signature }}
                </p>
                <p>{{ f.policy?.clauses?.close?.join("　") }}</p>
              </div>
            </div>
            <div class="box">
              <h4>签认及实绩</h4><div class="body journal">
                <div
                  v-for="(v,i) in journal.slice((page-1)*32,page*32)"
                  :key="i"
                >
                  {{ v }}
                </div>
              </div>
            </div>
          </section>
        </div>
        <footer>一票三联　{{ copies.join("、") }}　数据时间 {{ stamp(view.asOf) }}　纸面仅为当时快照，请扫码核对实时状态。</footer>
      </article>
    </template>
  </div>
</template>

<style scoped>
.paper-roll{overflow:auto;background:#e9eef3;padding:12px}.paper{background:white;color:#122332;width:390mm;min-height:273mm;margin:0 auto 14px;padding:5mm;font:9pt/1.38 "SimSun",serif;box-sizing:content-box}
.paper-heading,.columns{display:grid;gap:5mm;grid-template-columns:1fr auto 1fr;align-items:center;margin-bottom:2mm}
.paper-heading b{font-size:15pt}.paper-heading span{text-align:right}.columns{grid-template-columns:1.12fr 1fr;align-items:stretch}
.columns section{min-width:0;display:flex;flex-direction:column}.box{border:1px solid #2475a4;display:flex;flex:1;margin-top:-1px}
.body{min-width:0;flex:1;overflow-wrap:anywhere}.paper h4{writing-mode:vertical-rl;letter-spacing:2px;text-align:center;margin:0;padding:2mm;background:#bfe3f1;border-right:1px solid #2475a4}
.paper .yellow{background:#fff3ae}.paper .orange{background:#f7d7ad}.paper p{padding:1.1mm;margin:0;border-bottom:1px solid #83abcd}
.paper table{table-layout:fixed;border-collapse:collapse;width:100%;font-size:8pt}.paper th,.paper td{border:1px solid #6398bb;min-height:6mm;height:6mm;padding:.5mm;vertical-align:top;overflow-wrap:anywhere}
.paper th:first-child{width:20mm}.paper .brief{height:28mm}.paper .start{height:14mm}.qr{width:23mm;float:right}
.measures,.journal{font-size:8pt;line-height:1.27;padding:1mm}.journal{font:7.5pt/1.22 monospace}
@media print{
  @page{size:A3 landscape;margin:7mm}
  :global(body:has(.paper-roll) *){visibility:hidden}
  .paper-roll,.paper-roll *{visibility:visible!important}
  .paper-roll{position:absolute;inset:0 auto auto 0;padding:0;overflow:visible;background:white}
  .paper{display:block!important;margin:0;padding:0;width:402mm;min-height:277mm;break-after:page;print-color-adjust:exact}
  .paper:last-child{break-after:auto}
}
</style>
