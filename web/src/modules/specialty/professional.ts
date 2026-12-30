export const kinds: Record<string,string> = {
  ELEC:"电气预试",LIGHTNING:"防雷防静电",UPS:"蓄电池放电",RELAY:"继保定值",INTERLOCK:"联锁回路",
  TML:"定点测厚",LDAR:"泄漏检测",RAD:"放射源",WELD:"焊口",NDT:"无损检测",
};
export const labels: Record<string,string> = {
  register:"建档",record:"记录检测",recheck:"复验",repair:"登记修复",order:"转检修工单",delay:"延期进待办",
  rebase:"换段或重设基线",license:"登记许可证",dose:"登记个人剂量","source-state":"记录源状态",
  battery:"更换电池","request-change":"申请定值变更","apply-change":"按批准版实施","withdraw-change":"收回被退变更",
  draft:"编制定值单",submit:"送审",approval:"审批回执",execute:"执行",verify:"核对生效",
  weld:"登记焊接",heat:"热处理",commission:"检测委托",issue:"下达",test:"开始检测",report:"登记检测报告",close:"关闭委托",
  PLANNED:"待检测",REGISTERED:"已登记",OPEN:"待修复",DELAYED:"已进待办",RECTIFY:"需整改",RETEST:"待复验",
  DRAFT:"草稿",PENDING_APPROVAL:"审批中",ISSUED:"已下达",EXECUTED:"待核对",VERIFIED:"已核对",REJECTED:"已退回",
  WELDED:"已焊接",TESTING:"检测中",REPORTED:"已报告",CLOSED:"已关闭",REPAIRED:"已返修",
  PASS:"合格",FAIL:"不合格",WARN:"预警",ALARM:"报警",RETURNED:"已送返",RETIRED:"已退役",IN_USE:"在用",STORED:"贮存",
  SERVICE:"联锁投用率",WELDER:"焊工一次合格率",ORG:"单位一次合格率",LEAK:"密封点泄漏率",ON_TIME:"修复及时率",
};
export const label=(key?:string)=>key ? labels[key] ?? kinds[key] ?? key : "—";
export const dateTime=(date?:string)=>date ? new Date(date).toLocaleString("zh-CN",{timeZone:"Asia/Shanghai"}) : "—";
export const numeric=(v?:number)=>v==null?"—":Number(v.toPrecision(6));
