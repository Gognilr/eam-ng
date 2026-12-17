import { mount } from "@vue/test-utils";
import { defineComponent, ref } from "vue";
import ElementPlus from "element-plus";
import { describe, expect, it } from "vitest";
import ConditionTreeEditor from "@/modules/rule/components/ConditionTreeEditor.vue";

function editCondition(type: "DATE" | "DATETIME", op: string) {
  const model = ref<Record<string, unknown>>({ fact: "due", op, value: "" });
  const Host = defineComponent({
    components: { ConditionTreeEditor },
    setup: () => ({ model, facts: [{ key: "due", label: "到期日", type }] }),
    template: '<ConditionTreeEditor v-model="model" :facts="facts" />',
  });
  const wrapper = mount(Host, { global: { plugins: [ElementPlus] } });
  return { wrapper, input: wrapper.get("input[aria-label='条件值']"), model };
}

describe("WP-1.7 日期条件构建器（P2 §1.1）", () => {
  it.each([
    ["DATE", "within_last_days"],
    ["DATETIME", "within_next_days"],
  ] as const)("%s %s 使用整数天数，不把无效输入变成另一个合法条件", async (type, op) => {
    const { wrapper, input, model } = editCondition(type, op);
    for (const [text, expected] of [
      ["7", 7], ["0", 0], ["", ""], ["-1", "-1"], ["1.5", "1.5"],
      ["1x", "1x"], ["9007199254740993", "9007199254740993"],
    ] as const) {
      await input.setValue(text);
      expect(model.value).toEqual({ fact: "due", op, value: expected });
    }
    wrapper.unmount();
  });

  it("绝对日期比较仍提交 ISO 日期字符串", async () => {
    const { wrapper, input, model } = editCondition("DATE", "before");
    await input.setValue("2026-12-18");
    expect(model.value.value).toBe("2026-12-18");
    wrapper.unmount();
  });
});
