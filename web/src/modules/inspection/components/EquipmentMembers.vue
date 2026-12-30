<script setup lang="ts">
import ReferencePicker from "./ReferencePicker.vue";
import type { Choice } from "../references";

const members = defineModel<Choice[]>({ required: true });
function add(row: Choice) {
  if (!members.value.some((item) => item.id === row.id)) members.value = [...members.value, row];
}
function move(index: number, delta: number) {
  const next = [...members.value];
  const [item] = next.splice(index, 1);
  if (!item) return;
  next.splice(index + delta, 0, item);
  members.value = next;
}
</script>

<template>
  <div>
    <p v-if="!members.length">
      尚未选择设备。
    </p>
    <ol
      v-else
      class="inspection-options"
    >
      <li
        v-for="(item, index) in members"
        :key="item.id"
      >
        <span>{{ item.label }}</span>
        <button
          type="button"
          :disabled="index === 0"
          @click="move(index, -1)"
        >
          上移
        </button>
        <button
          type="button"
          :disabled="index + 1 === members.length"
          @click="move(index, 1)"
        >
          下移
        </button>
        <button
          type="button"
          @click="members = members.filter((row) => row.id !== item.id)"
        >
          移除
        </button>
      </li>
    </ol>
    <ReferencePicker
      kind="route-equipment"
      caption="设备"
      add
      @select="add"
    />
  </div>
</template>
