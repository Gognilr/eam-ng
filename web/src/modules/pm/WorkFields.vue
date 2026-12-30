<script setup lang="ts">
import type { components } from "@/api/generated/schema";
const work = defineModel<components["schemas"]["PmWork"]>({ required: true });
</script>
<template>
  <fieldset>
    <legend>作业内容和预估</legend>
    <div class="bar">
      <label>项目<input
        v-model.trim="work.title"
        required
        maxlength="460"
      ></label>
      <label>检修类别<select v-model="work.level"><option value="MAJOR">大修</option><option value="MEDIUM">中修</option>
        <option value="MINOR">小修</option><option value="ITEM">项修</option></select></label>
      <label>停机<select v-model="work.stop"><option :value="undefined">无需停机</option><option value="SWITCH">切换备机</option><option value="UNIT">装置停工</option></select></label>
      <label>工时<input
        v-model.number="work.hours"
        type="number"
        step="0.01"
        min="0.01"
        required
      ></label>
      <label>费用（元）<input
        v-model.number="work.cost"
        type="number"
        min="0"
        step="0.01"
        required
      ></label>
      <label>作业票需求<input
        :value="work.permits.join('，')"
        @change="work.permits=($event.target as HTMLInputElement).value.split(/[,，]/).map(s=>s.trim()).filter(Boolean)"
      ></label>
    </div>
    <div
      v-for="(part,n) in work.parts"
      :key="n"
      class="bar"
    >
      <label>存货编码<input
        v-model.trim="part.code"
        required
      ></label><label>备件名称<input
        v-model.trim="part.name"
        required
      ></label>
      <label>单位<input
        v-model.trim="part.unit"
        required
      ></label><label>用量<input
        v-model.number="part.quantity"
        type="number"
        step="any"
        min="0"
        required
      ></label>
      <button
        type="button"
        @click="work.parts.splice(n,1)"
      >
        移除
      </button>
    </div>
    <button
      type="button"
      @click="work.parts.push({code:'',name:'',unit:'',quantity:1})"
    >
      添加备件
    </button>
  </fieldset>
</template>
