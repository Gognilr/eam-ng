<script setup lang="ts">
defineProps<{ value: unknown }>();
const keys: Record<string,string> = {
  sourceType:"来源类型",closedOn:"关闭日",specialty:"专业",command:"申请",line:"核定内容",storeName:"机旁库",changedAt:"库存时间",title:"项目",level:"修别",stop:"停机方式",hours:"工时",cost:"费用",permits:"作业票",parts:"备件",classification:"设备类",
  code:"编码",unit:"单位",name:"名称",quantity:"用量",originalDate:"原始日期",originalHours:"原始小时",scope:"适用范围",effective:"生效日期",
  start:"开始日期",end:"结束日期",equipment:"设备",executor:"执行单位",backlog:"停机待办",annual:"年度项",dailyHours:"日工时",
  task:"任务",type:"类型",reason:"原因",reasonCode:"原因分类",action:"动作",ids:"到期项",until:"延期至",item:"计划项",proposed:"变更内容",
  estimate:"预估",work:"作业",procedure:"规程版本",point:"部位",checkItem:"监测项目",severity:"异常等级",failureMode:"失效模式",
  post:"岗位",org:"组织",mode:"周期方式",statutory:"法定",interval:"周期",month:"月份",firstDate:"首次日期",firstHours:"首次小时",
  runtimeHours:"间隔小时",manual:"单机覆盖",rule:"日程规则",standard:"标准",scheduleId:"日程",request:"在办申请",anomaly:"异常",
  deferrals:"已延期次数",priority:"优先级",cycle:"检修周期",steps:"步骤",text:"内容",section:"章节",control:"质控点",measured:"实测",
  lower:"下限",upper:"上限",acceptance:"验收",category:"类别",oil:"油品",grade:"牌号",oilId:"油品编号",checkpoint:"检查点",
  checkpointVersion:"检查点版本",change:"换油",changeDays:"换油天数",changeDate:"首次换油",refill:"补油",refillDays:"补油天数",refillDate:"首次补油",
  capturedAt:"现场时间",person:"执行人",terminal:"现场终端",tagVersion:"标签版本",abnormal:"异常",note:"说明",photos:"照片编号",onTime:"按期",
};
const text: Record<string,string> = {true:"是",false:"否",FIXED:"固定",FLOATING:"浮动",MONTHLY:"月计划",ANNUAL:"年计划",MAJOR:"大修",MEDIUM:"中修",
  MINOR:"小修",ITEM:"项修",LUBE_CHANGE:"换油",LUBE_REFILL:"补油",UNIT:"装置停工",SWITCH:"切换备机",SKIP:"跳过",DEFER:"延期"};
</script>
<template>
  <ol v-if="Array.isArray(value)">
    <li
      v-for="(v,i) in value"
      :key="i"
    >
      <DetailFields :value="v" />
    </li>
  </ol>
  <dl v-else-if="value && typeof value==='object'">
    <template
      v-for="(v,k) in (value as Record<string,unknown>)"
      :key="k"
    >
      <template v-if="v!=null && v!=='' && !(Array.isArray(v)&&!v.length)">
        <dt>{{ keys[k]??k }}</dt><dd><DetailFields :value="v" /></dd>
      </template>
    </template>
  </dl>
  <span v-else>{{ text[String(value)]??value }}</span>
</template>
<style scoped>
dl { display:grid; grid-template-columns:max-content 1fr; gap:5px 12px; margin:0; overflow-wrap:anywhere }
dt { color:#536579 } dd { margin:0; white-space:pre-wrap } ol { margin:0; padding-left:22px }
</style>
