export const actions: Record<string,string> = {
  commander:"登记总指挥", propose:"项目库申报", assess:"专业评审", freeze:"冻结范围", scope:"申请增减",
  "apply-scope":"执行已批变更",generate:"按规程生成工单",network:"编辑网络计划",daily:"填写日报",
  "blind-list":"登记盲板", "blind-update":"更新盲板", "blind-confirm":"确认复位", resource:"登记资源与方案",
  meeting:"记录调度会",issue:"登记调度问题",follow:"跟进问题",resolve:"复查销项","link-order":"转整改工单",
  template:"设置装置检查表","start-review":"分工并开始审查",check:"逐项确认",finding:"登记三查四定",
  conclude:"签署同意结论并送审",decline:"不同意开车",requirements:"确认专业要求",evidence:"核对专业原件",
  "accept-item":"分项验收","final-stage":"进入竣工验收",trial:"登记试车","accept-project":"项目验收",
  checklist:"核定必交清单",document:"提交归档资料","new-asset":"新增设备草稿","confirm-asset":"确认移交设备",
  "submit-asset":"申请建档复核","create-asset":"建档并安装",retire:"发起旧设备报废",archive:"签署归档移交",
  "evaluate-contractor":"评价承包商",evaluate:"提交总结与后评价",decision:"审批回执",
};
export const words: Record<string,string> = {
  WAIT_INSTALL:"待加",INSTALLED:"已加",WAIT_REMOVE:"待拆",REMOVED:"已拆",RETAINED:"按设计保留",
  MANUAL:"人工新增",BACKLOG:"停机待办",WORKSHOP:"车间申报",REFORM:"技改项目",INSPECTION:"到期检验",
  INCLUDED:"已纳入",REVIEWED:"评审通过",SUBMITTED:"待评审",APPROVED:"已批准",PENDING_APPROVAL:"审批中",
  ADD:"追加",REMOVE:"删减",REJECTED:"未通过",APPLIED:"已生效",PASS:"通过",REJECT:"不通过",
  DESIGN:"设计漏项",QUALITY:"质量隐患",UNFINISHED:"未完工程",SAFETY:"安全",PROGRESS:"进度",RESOURCE:"资源",
  STAFF:"人员",MACHINE:"机具",STOP:"停工方案",START:"开工方案",DRAFT:"未开始",CHECKING:"检查中",
  CONCLUDING:"结论审批中",NOT_APPROVED:"不同意开车",ISSUE:"发现问题",PASSED:"通过",FAILED:"未通过",
};
export const word=(key?:string)=>key ? words[key]??key : "待核";
export const sections:Record<string,string[]> = {
  "范围与计划":["commander","propose","assess","freeze","scope","apply-scope","generate","network","daily","resource"],
  "调度与盲板":["meeting","issue","follow","link-order","resolve","blind-list","blind-update","blind-confirm"],
  "验收与审查":["requirements","evidence","accept-item","template","start-review","check","finding","decline","conclude","final-stage","trial","accept-project"],
  "移交与总结":["checklist","document","new-asset","confirm-asset","submit-asset","create-asset","retire","archive","evaluate-contractor","evaluate"],
};
