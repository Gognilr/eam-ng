import { describe, expect, it, vi } from "vitest";
import { mount } from "@vue/test-utils";
import { createPinia } from "pinia";
import ElementPlus from "element-plus";
import { useAuthStore } from "@/app/stores/auth";
import MasterFields from "@/modules/asset/components/MasterFields.vue";
vi.mock("@/modules/asset/components/LedgerTree.vue",async ()=>{
  const {defineComponent,h}=await import("vue");
  return {default:defineComponent({emits:["select"],setup(_,ctx){
    return ()=>h("button",{class:"pick",onClick:()=>ctx.emit("select","k")},"选择子类");
  }})};
});
import { changesFor, draftFor, summaryRows } from "@/modules/asset/master-application";

describe("AC-ASSET-001 设备单笔送审内容",()=>{
  const archive={name:"原泵",version:4,id:"e",serialNo:"X",ownerOrgId:"protected",attrs:{size:0,enabled:false},attrVersionId:"t",specialEquipment:false};
  it("只发送实际变化，混改保留清空值，不携带归属",()=>{
    const draft=draftFor(archive);
    draft.serialNo="";draft.name="新泵";
    expect(changesFor(archive,draft)).toEqual({version:4,serialNo:null,name:"新泵"});
  });
  it("完整参数原值冻结，不合并隐藏身份",()=>{
    const draft=draftFor(archive);
    draft.attrs.size=1;
    expect(changesFor(archive,draft)).toEqual({version:4,attrs:{size:1,enabled:false},attrVersionId:"t"});
    expect(archive.attrs.size).toBe(0);
  });
  it("重提恢复显式清空与旧版，不使用新档案版本覆盖",()=>{
    expect(()=>draftFor(archive,{version:3,name:"旧版"})).toThrow();
    expect(draftFor(archive,{version:4,serialNo:null}).serialNo).toBeNull();
  });
  it("审批摘要保留零、否及空值",()=>{
    const rows=summaryRows({special_equipment:{before:false,after:true},dynamic_seal_count:{before:0,after:null}});
    expect(rows.map(x=>[x.before,x.after])).toEqual([["否","是"],["0","未登记"]]);
  });
});

it("AC-ASSET-001 首次选择分类立即填写当前模板，原件旧版本保留且不套用新模板", async () => {
  const pinia=createPinia();
  useAuthStore(pinia).setUser({ id:"u",username:"test",permissions:["asset:class:view"] });
  vi.stubGlobal("fetch",vi.fn(async (req:Request)=>{
    const path=new URL(req.url).pathname;
    if(req.method!=="GET")throw new Error("不应有写入");
    const json=(v:unknown)=>new Response(JSON.stringify(v),{headers:{"Content-Type":"application/json"}});
    if(path.endsWith("/dicts"))return json([]);
    if(path.endsWith("/classes/k"))return json({level:3,enabled:true});
    if(path.endsWith("/templates/k"))return json({versionId:"new",fields:[{code:"power",name:"铭牌功率",type:"NUMBER"}]});
    throw new Error("未登记读取");
  }));
  const global={plugins:[pinia,ElementPlus]};
  const receive=vi.fn();
  const first=mount(MasterFields,{global,props:{creating:true,modelValue:{attrs:{}},"onUpdate:modelValue":receive}});
  const old={classId:"k",attrVersionId:"old",attrs:{power:8}};
  const existing=mount(MasterFields,{global,props:{creating:false,modelValue:old}});
  try{
    await first.get(".pick").trigger("click");
    await vi.waitFor(()=>expect(first.text()).toContain("铭牌功率"));
    expect(receive).toHaveBeenCalledWith(expect.objectContaining({classId:"k",attrVersionId:"new"}));
    await vi.waitFor(()=>expect(existing.text()).toContain("旧值保留"));
    expect(existing.text()).not.toContain("铭牌功率");
    expect(old.attrs.power).toBe(8);
  }finally{first.unmount();existing.unmount();vi.unstubAllGlobals();}
});
