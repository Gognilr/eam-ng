import { actions } from "./turnaround";
export const names:Record<string,string>={
  ...Object.fromEntries(Object.entries(actions).map(([key,title])=>["ta-"+key,title])),
  create:"申请",configure:"维护项目类型",template:"配置验证清单",edit:"补充申请",submit:"提交申请",assessed:"完成风险评估",
  task:"新增实施任务",done:"回报完成","to-verify":"进入验证",verify:"记录验证",close:"验证并关闭",extend:"申请延期",
  "restore-done":"确认恢复原状",cancel:"取消单据",design:"技术方案与预算",contract:"登记中标及合同",proposal:"提交施工方案",
  review:"审查施工方案",briefing:"组织交底","next-stage":"完成本阶段","return-stage":"退回前一阶段",suspend:"暂停项目",
  resume:"恢复项目",milestone:"维护里程碑",subitem:"新增分项",order:"生成施工工单",progress:"填报进度",
  change:"发起设计变更或签证","submit-change":"提交变更审批","cancel-change":"取消变更",allocate:"核对合同归属",
  machine:"核对机具",intermediate:"中间验收","safety-note":"记录安全检查",approval:"审批回执","attach-moc":"关联变更",
  "work-closed":"回传完工",receive:"承接来源","from-source":"来源转入","linked-closed":"关联任务完成",
  APPLY:"立项申报",APPROVAL:"立项审批",DESIGN:"方案与预算",TENDER:"合同登记",PREPARE:"开工准备",EXECUTE:"施工管理",
  MID_ACCEPT:"中间验收",FINAL_ACCEPT:"竣工验收",HANDOVER:"移交",POST_EVAL:"后评价",CLOSED:"已关闭",SUSPENDED:"暂停",
  DRAFT:"草稿",ASSESSING:"评估中",APPROVING:"审批中",IMPLEMENTING:"实施中",VERIFYING:"验证中",EXPIRED_PENDING:"到期待恢复",
  REJECTED:"已驳回",CANCELLED:"已取消",MAJOR:"重大",SIGNIFICANT:"较大",GENERAL:"一般",SUBMITTED:"待审查",RETURNED:"已退回",
  APPROVED:"通过",PENDING_APPROVAL:"待审批",TECH:"技术交底",SAFETY:"安全交底",VISA:"现场签证",LABOR:"人工",MACHINE:"机具",
};
export const label=(code?:string)=>code?names[code]??code:"—";
