<script setup lang="ts">
import { computed } from "vue";
import type { components } from "@/api/generated/schema";
import { label } from "./labels";
const props=defineProps<{detail:components["schemas"]["MocView"]}>();
const file=computed(()=>props.detail.file);
</script>
<template>
  <template v-if="file">
    <section>
      <h2>变更与风险</h2>
      <p>{{ file.content }}　原因　{{ file.reason }}</p>
      <p>{{ label(file.level) }}　{{ file.method }}　{{ file.pssr?"须做开车前安全审查":"" }}　{{ file.approved&&!file.restored?"已有批准记录":"尚无有效实施依据" }}</p>
      <p v-if="file.temporary">
        临时变更至 {{ file.expireOn }}　{{ file.restored?"已恢复原状":"" }}
      </p>
      <p v-if="file.deadline">
        紧急变更补办期限 {{ file.deadline }}
      </p>
      <p
        v-for="a in file.affected"
        :key="a.id"
      >
        {{ a.kind }} · {{ a.description }}　{{ a.id }}
      </p>
      <p
        v-for="r in file.risks"
        :key="r.hazard"
      >
        {{ r.hazard }}　{{ r.consequence }}　措施 {{ r.measure }}
      </p>
      <p>{{ file.conclusion }}</p>
    </section>
    <section>
      <h2>实施任务</h2>
      <table>
        <thead><tr><th>任务</th><th>责任人</th><th>期限</th><th>关联原件</th><th>完成依据</th></tr></thead>
        <tbody>
          <tr
            v-for="t in file.tasks"
            :key="t.id"
          >
            <td>{{ t.content }}</td><td>{{ t.owner }}</td><td>{{ t.due }}</td>
            <td>
              <RouterLink
                v-if="t.linkId"
                :to="(t.linkType==='WO'?'/maint/work-orders/':'/project/projects/')+t.linkId"
              >
                {{ t.linkType }} · {{ t.linkId }}
              </RouterLink>
            </td>
            <td>{{ t.result??"待完成" }} {{ t.doneAt }}</td>
          </tr>
        </tbody>
      </table>
    </section>
    <section v-if="file.checklist?.length">
      <h2>实施后验证</h2>
      <p
        v-for="(item,i) in file.checklist"
        :key="item"
      >
        {{ item }}　{{ file.verification?.[i]?.result }}　{{ file.verification?.[i]?.note }}
      </p>
    </section>
  </template>
</template>
