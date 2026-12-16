<script setup lang="ts">
import { describeCode, techStates, useStates } from "../presentation";

defineProps<{ usage?: string; technical?: string }>();
</script>

<template>
  <span class="equipment-state">
    <span>
      <i
        v-if="usage && ['RUNNING', 'STANDBY', 'UNDER_REPAIR', 'OUTSOURCED', 'IDLE', 'SEALED'].includes(usage)"
        :data-shape="usage"
        aria-hidden="true"
      />{{ describeCode(useStates, usage) }}
    </span>
    <span :data-tech="technical">{{ describeCode(techStates, technical) }}</span>
  </span>
</template>

<style scoped>
.equipment-state { display: inline-flex; flex-wrap: wrap; gap: 4px 12px; align-items: center; }
[data-shape] { display: inline-block; height: 10px; width: 10px; margin-right: 6px; border: 1px solid currentColor; border-radius: 50%; }
[data-shape=RUNNING] { background: currentColor; }
[data-shape=UNDER_REPAIR] { border-left-width: 5px; }
[data-shape=OUTSOURCED] { border-style: dashed; }
[data-shape=IDLE], [data-shape=SEALED] { border-radius: 0; }
[data-shape=SEALED] { background: var(--c-text-2); }
[data-tech=DEFECTIVE] { color: var(--c-warn-text); }
[data-tech=BAD] { color: var(--c-alarm); }
</style>
