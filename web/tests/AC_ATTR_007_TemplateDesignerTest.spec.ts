import { mount } from "@vue/test-utils";
import { describe, expect, it, vi } from "vitest";
import type { components } from "@/api/generated/schema";
import { routesForMenuPath } from "@/app/router";
import AttrTemplateEditor from "@/modules/attr/components/AttrTemplateEditor.vue";
import DynamicAttributeForm from "@/modules/attr/components/DynamicAttributeForm.vue";
import type { AttributeDefinition } from "@/modules/attr/types";

type TemplateDetail = components["schemas"]["AttrTemplateDetail"];
type TemplateVersion = components["schemas"]["AttrVersionView"];

function detailFor(status: "DRAFT" | "PUBLISHED"): {
  detail: TemplateDetail;
  version: TemplateVersion;
} {
  const definition: AttributeDefinition = {
    groups: [{ code: "body", name: "基本参数" }],
    fields: [{ code: "ratedPower", name: "额定功率", type: "NUMBER", required: true, unit: "kW" }],
    subtables: [],
    recordTypes: [],
  };
  const version = {
    id: "version-1",
    templateId: "template-1",
    versionNo: 1,
    status,
    definition,
    version: 0,
  } as unknown as TemplateVersion;
  return {
    detail: {
      id: "template-1",
      code: "PUMP",
      name: "泵类参数",
      targetKind: "EQUIP_CLASS",
      currentVersionId: status === "PUBLISHED" ? "version-1" : undefined,
      versions: [version],
    } as TemplateDetail,
    version,
  };
}

describe("AC-ATTR-007 属性模板设计器与动态表单", () => {
  it("通过服务端菜单路径注册模板设计器", () => {
    expect(routesForMenuPath("/attr/templates").map((route) => route.name)).toEqual([
      "attr-templates",
    ]);
  });

  it("可编辑草稿字段并提交完整定义", async () => {
    const fixture = detailFor("DRAFT");
    const onSave = vi.fn();
    const wrapper = mount(AttrTemplateEditor, {
      props: { ...fixture, canEdit: true, canPublish: true, onSave },
    });

    await wrapper.get('[aria-label="字段名称"]').setValue("额定功率");
    await wrapper.get("button.button.primary").trigger("click");

    const saved = onSave.mock.calls[0]?.[0] as {
      definition: AttributeDefinition;
    };
    expect(saved.definition.fields[0]?.name).toBe("额定功率");
    expect(wrapper.text()).toContain("发布版本");
  });

  it("已发布版本只读，并允许创建后续草稿", () => {
    const fixture = detailFor("PUBLISHED");
    const wrapper = mount(AttrTemplateEditor, {
      props: { ...fixture, canEdit: true, canPublish: true },
    });

    expect(wrapper.text()).toContain("创建后续草稿");
    expect(wrapper.find("button.button.primary").exists()).toBe(false);
    expect(wrapper.get('[aria-label="字段名称"]').attributes("disabled")).toBeDefined();
    expect(wrapper.get('[aria-label="字段编码"]').attributes("readonly")).toBeDefined();
  });

  it("按模板字段类型渲染必填输入控件和枚举选项", () => {
    const definition: AttributeDefinition = {
      fields: [
        { code: "tag", name: "位号", type: "TEXT", required: true },
        { code: "pressure", name: "压力", type: "NUMBER", precision: 1 },
        { code: "startDate", name: "投用日期", type: "DATE" },
        { code: "inService", name: "在用", type: "BOOLEAN" },
        {
          code: "sealType",
          name: "密封型式",
          type: "ENUM",
          required: true,
          options: [{ code: "MECH", name: "机械密封" }],
        },
        { code: "manual", name: "说明书", type: "FILE" },
      ],
    };
    const wrapper = mount(DynamicAttributeForm, {
      props: { definition, modelValue: {} },
    });

    expect(wrapper.get('[aria-label="位号"]').attributes("type")).toBe("text");
    expect(wrapper.get('[aria-label="位号"]').attributes("required")).toBeDefined();
    expect(wrapper.get('[aria-label="压力"]').attributes("type")).toBe("number");
    expect(wrapper.get('[aria-label="投用日期"]').attributes("type")).toBe("date");
    expect(wrapper.get('[aria-label="在用"]').attributes("type")).toBe("checkbox");
    expect(wrapper.get('[aria-label="密封型式"] option[value="MECH"]').text()).toBe("机械密封");
    expect(wrapper.get('[aria-label="说明书"]').attributes("type")).toBe("file");
  });

  it("预览值按字段类型写入模型，不做格式舍入", async () => {
    const definition: AttributeDefinition = {
      fields: [{ code: "pressure", name: "压力", type: "NUMBER", precision: 1 }],
    };
    const onModelUpdate = vi.fn();
    const wrapper = mount(DynamicAttributeForm, {
      props: { definition, modelValue: {}, "onUpdate:modelValue": onModelUpdate },
    });

    await wrapper.get('[aria-label="压力"]').setValue("1.25");

    expect(onModelUpdate).toHaveBeenCalledWith({ pressure: 1.25 });
  });
});
