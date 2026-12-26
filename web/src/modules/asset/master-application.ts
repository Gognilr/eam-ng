import type { components } from "@/api/generated/schema";
type S = components["schemas"];
export type Archive=S["EquipmentArchiveRef"];
export type Application=S["SingleEquipmentView"];
export type Input=S["SingleEquipmentInput"];
type NewRecord=S["EquipmentCreateRequest"];
type Update=S["EquipmentUpdateRequest"];
export type Draft=Partial<Omit<NewRecord,"attrs">> & {attrs: Record<string,unknown>};
export const labels:Record<string,string>={
  name:"设备名称",remark:"备注",classId:"设备分类",manufacturerId:"制造商",modelId:"设备型号",serialNo:"出厂编号",
  manufactureDate:"制造日期",commissionDate:"投用日期",specialEquipment:"特种设备",seKindCode:"特种设备种类",seCatalogCode:"监管目录",
  assetCategoryCode:"资产类别",finAssetNo:"财务资产编号",designTagNo:"设计位号",dynamicSealCount:"动密封点",staticSealCount:"静密封点",
  parameters:"模板参数",attrs:"设备参数",attrVersionId:"参数版本",useStatus:"使用状态",techStatus:"技术状况",
  custodianOrgId:"保管单位",locationId:"安装位置",specialtyCode:"专业",domainCode:"设备域",
};
const shared=["name","remark","classId","manufacturerId","modelId","serialNo","manufactureDate","commissionDate",
  "specialEquipment","seKindCode","seCatalogCode","assetCategoryCode","finAssetNo","designTagNo","dynamicSealCount","staticSealCount"] as const;
export function record(value:unknown):value is Record<string,unknown>{return !!value&&typeof value==="object"&&!Array.isArray(value);}
function copy<T>(value:T):T{return JSON.parse(JSON.stringify(value)) as T;}
export function draftFor(archive?:Archive,previous?:unknown):Draft{
  const old=record(previous)?previous:{};
  if(archive && previous && old.version!==archive.version)throw new Error("申请版本已过期，请重新核对当前档案。");
  const input={...archive,...old};
  const keys=archive?[...shared,"attrs","attrVersionId"]:[...shared,"attrs","attrVersionId","custodianOrgId","locationId","useStatus","techStatus"];
  return copy({specialEquipment:false,attrs:{},...Object.fromEntries(keys.filter(k=>k in input).map(k=>[k,(input as Record<string,unknown>)[k]])),...(!record(input.attrs)?{attrs:{}}:{})});
}
const normal=(value:unknown)=>value===""||value==null?null:value;
export function changesFor(original:Archive,draft:Draft):Update{
  if(original.version==null)throw new Error("缺少档案版本。");
  const body:Update={version:original.version};
  for(const key of shared){
    const value=normal(draft[key]);
    if(value!==normal(original[key]))Object.assign(body,{[key]:value});
  }
  if(draft.classId!==original.classId||draft.attrVersionId!==original.attrVersionId||JSON.stringify(draft.attrs)!==JSON.stringify(original.attrs??{})){
    if(!draft.attrVersionId)throw new Error("请读取当前参数模板。");
    body.attrVersionId=draft.attrVersionId;
    body.attrs=copy(draft.attrs);
  }
  if(Object.keys(body).length===1)throw new Error("尚未修改档案。");
  return body;
}
export function buildInput(original:Archive|undefined,draft:Draft,reason:string,previousId?:string):Input{
  if(!draft.name?.trim())throw new Error("请填写设备名称。");
  const common={reason:reason.trim(),previousId};
  if(original)return {...common,equipmentId:original.id,update:changesFor(original,draft)};
  if(!draft.classId||!draft.manufacturerId||!draft.modelId||!draft.attrVersionId)throw new Error("请选齐分类、制造商、型号和参数模板。");
  if(!draft.custodianOrgId===!draft.locationId)throw new Error("请选择保管单位或安装位置。");
  if(!draft.useStatus||!draft.techStatus)throw new Error("请明确设备使用状态和技术状况。");
  const create=copy(draftFor(undefined,draft));
  for(const k of Object.keys(create) as (keyof Draft)[])if(normal(create[k])===null)delete create[k];
  return {...common,create:create as NewRecord};
}
function value(v:unknown):string{
  if(v==null)return "未登记";
  if(typeof v==="boolean")return v?"是":"否";
  if(record(v))return Object.entries(v).map(([k,x])=>k+" = "+value(x)).join("，")||"无参数";
  return Array.isArray(v)?v.map(value).join("、"):String(v);
}
export function summaryRows(diff:unknown){
  if(!record(diff))return [];
  return Object.entries(diff).map(([key,row])=>{
    if(!record(row))throw new Error("申请摘要不完整。");
    const label=labels[key.replace(/_([a-z])/g,(_,c:string)=>c.toUpperCase())]??key;
    return {label,before:value(row.before),after:value(row.after)};
  });
}
