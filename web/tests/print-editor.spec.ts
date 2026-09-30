import { mount } from "@vue/test-utils";
import { describe, expect, it, vi } from "vitest";
import PrintVersionEditor from "@/modules/print/components/PrintVersionEditor.vue";
describe("print version editor", () => {
  it("renders actions from server and locks content when save is absent", () => {
    const wrapper = mount(PrintVersionEditor, {
      props: { version: { html: "<p>受控</p>", css: "", availableActions: [] } },
    });
    expect(wrapper.find('[data-action="save"]').exists()).toBe(false);
    expect(wrapper.find('[data-action="publish"]').exists()).toBe(false);
    expect(wrapper.get('[aria-label="模板 HTML"]').attributes("disabled")).toBeDefined();
  });
  it("emits versioned save without determining a transition locally", async () => {
    const onSave = vi.fn();
    const wrapper = mount(PrintVersionEditor, {
      props: {
        version: { version: 3, html: "<p>受控</p>", css: "", availableActions: ["save"] },
        onSave,
      },
    });
    await wrapper.get('[data-action="save"]').trigger("click");
    expect(wrapper.get('[data-action="save"]').attributes()).not.toHaveProperty("disabled");
    expect(wrapper.text()).not.toContain("示例模型 JSON 格式无效");
    expect(onSave).toHaveBeenCalledExactlyOnceWith({
      version: 3,
      html: "<p>受控</p>",
      css: "",
      layout: { sections: [] },
      sampleModel: {},
    });
    expect(wrapper.find('[data-action="publish"]').exists()).toBe(false);
  });
});
