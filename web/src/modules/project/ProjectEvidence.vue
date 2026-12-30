<script setup lang="ts">
import { computed } from "vue";
import type { components } from "@/api/generated/schema";
import { label } from "./labels";
const props=defineProps<{detail:components["schemas"]["ProjectView"]}>();
const file=computed(()=>props.detail.file);
function money(v?:number){return v==null?"待核":v.toLocaleString("zh-CN",{minimumFractionDigits:2,maximumFractionDigits:4});}
</script>
<template>
  <template v-if="file">
    <section>
      <h2>立项依据</h2>
      <p>{{ file.necessity }}　项目负责人 {{ file.manager??"待指定" }}</p>
      <p>{{ file.start }} 至 {{ file.end }}　估算 {{ money(file.estimate) }} 元</p>
      <p>{{ file.settings?.stages?.map(label).join(" → ") }}</p><p>{{ file.design }}　{{ file.budgetNote }}</p>
      <RouterLink
        v-if="file.moc"
        :to="'/moc/mocs/'+file.moc"
      >
        查技改变更依据
      </RouterLink>
      <p
        v-for="(v,k) in file.extra"
        :key="k"
      >
        {{ k }}　{{ v }}
      </p>
    </section>
    <section>
      <h2>开工准备与现场核对</h2>
      <p
        v-for="r in file.reviews"
        :key="r.revision"
      >
        第 {{ r.revision }} 版　{{ r.proposal }} · {{ label(r.result) }}　{{ r.opinion }}　{{ r.reviewer }}
      </p>
      <p
        v-for="b in file.briefings"
        :key="b.id"
      >
        第 {{ b.revision }} 版　{{ label(b.kind) }} · {{ b.content }}　已签 {{ b.signed?.length }} / {{ b.attendees?.length }} 人
      </p>
      <p
        v-for="m in file.machines"
        :key="m.line"
      >
        机具 {{ m.serial }} · 物资单 {{ m.pass }} · 行 {{ m.line }}
      </p>
      <p
        v-for="r in detail.readiness"
        :key="r.item"
      >
        <strong>{{ file.items?.find(i=>i.id===r.item)?.title??"项目" }} · {{ r.state }}</strong>　{{ r.missing?.join("。") }}
      </p>
      <p class="warning">
        项目准备不代表现场开工许可。作业人员、机具和票据须逐项核准。
      </p>
      <p
        v-for="(n,i) in file.notes"
        :key="i"
      >
        {{ n }}
      </p>
    </section>
    <section>
      <h2>里程碑与施工分项</h2>
      <p
        v-for="m in file.milestones"
        :key="m.id"
      >
        {{ m.title }}　计划 {{ m.planned }}　实际 {{ m.actual??"未完成" }}　{{ m.percent }}%
        <span
          v-if="(detail.delayDays?.[m.id??'']??0)>0"
          class="warning"
        >滞后 {{ detail.delayDays?.[m.id??''] }} 天</span>
        <span v-else>偏差 {{ detail.delayDays?.[m.id??''] }} 天</span>
      </p>
      <table>
        <thead><tr><th>分项</th><th>设备</th><th>工单</th><th>进度</th><th>完工依据</th></tr></thead><tbody>
          <tr
            v-for="x in file.items"
            :key="x.id"
          >
            <td>
              {{ x.title }} <RouterLink
                v-if="x.backlog"
                :to="'/pm/backlog/'+x.backlog"
              >
                原待办
              </RouterLink>
            </td>
            <td>{{ x.equipment }}</td><td>
              <RouterLink
                v-if="x.order"
                :to="'/maint/work-orders/'+x.order"
              >
                {{ detail.orders?.find(w=>w.id===x.order)?.no }}
              </RouterLink>
            </td>
            <td>{{ x.percent }}%</td><td>{{ x.completion??"待执行" }} {{ x.completedAt }}</td>
          </tr>
        </tbody>
      </table>
      <p
        v-for="a in file.acceptance"
        :key="a.id"
      >
        {{ a.kind }}　{{ a.result }}　{{ a.note }}　签认 {{ a.signature??"待现场签认" }}
      </p>
    </section>
    <section>
      <h2>合同参考、设计变更与签证</h2>
      <RouterLink to="/contractor">
        办理承包商准入
      </RouterLink>
      <p
        v-for="c in file.contracts"
        :key="c.id"
      >
        {{ c.number }}　{{ c.winner }}　{{ money(c.amount) }} 元　{{ c.company??"待关联名录" }}
      </p>
      <p
        v-for="v in file.changes"
        :key="v.id"
      >
        {{ v.no }}　{{ v.kind==="VISA"?"现场签证":"设计变更" }} · {{ v.note }}　{{ money(v.amount) }} 元　
        {{ label(v.status) }}　{{ v.opinion }}　{{ v.instance }} <RouterLink
          v-if="v.moc"
          :to="'/moc/mocs/'+v.moc"
        >
          变更依据
        </RouterLink>
        <span v-if="v.person">现场签认 {{ v.signature??"待平板签认" }}</span>
      </p>
    </section>
    <section>
      <h2>费用对账（元）</h2>
      <p>预算 {{ money(detail.expenses?.budget) }}　实际 {{ money(detail.expenses?.actual) }}　排除已含部分的试算 {{ money(detail.expenses?.trial) }}</p>
      <p>实际按工单、合同参考及已批签证相加。试算仅供逐笔核对。</p>
      <table>
        <thead><tr><th>类别</th><th>来源</th><th>金额</th><th>合同归属与依据</th></tr></thead><tbody>
          <tr
            v-for="r in detail.expenses?.lines"
            :key="r.id"
          >
            <td>{{ label(r.kind) }}</td><td>{{ r.reference }} {{ r.id }}</td><td>{{ money(r.amount) }}</td>
            <td v-if="r.allocation">
              {{ file.contracts?.find(c=>c.id===r.allocation?.contract)?.number }}　{{ r.allocation.included?"合同已含":"另计" }}
              {{ r.allocation.basis }} · {{ r.allocation.confirmedBy }}
            </td><td v-else>
              —
            </td>
          </tr>
        </tbody>
      </table>
    </section>
  </template>
</template>
