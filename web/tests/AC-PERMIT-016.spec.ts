import { mount } from "@vue/test-utils";
import { expect, test } from "vitest";
import PermitPaper from "../src/modules/permit/PermitPaper.vue";
import type { Model } from "../src/modules/permit/permit";

test("AC-PERMIT-016 两组各十四次检测，第二十九次同号续页，三联各自完整", () => {
  const view: Model["PermitView"] = {
    file: {
      number: "TEST-0001",
      policy: { copies: ["甲", "乙", "丙"] },
      plan: { gases: [{ point: "虚构测点", item: "氧气" }] },
      readings: Array.from({ length: 29 }, (_, index) => ({
        sample: { index: 0, reading: 100 + index, unit: "VOL%" },
      })),
    },
  };
  const wrapper = mount(PermitPaper, { props: { view } });
  const pages = wrapper.findAll(".paper");
  expect(pages).toHaveLength(6);
  for (const i of [0, 2, 4]) {
    const tables = pages[i]!.findAll(".columns section:first-child table");
    expect(tables).toHaveLength(2);
    for (const table of tables) expect(table.findAll("thead th")).toHaveLength(15);
    expect(tables[0]!.text()).toContain("113 VOL%");
    expect(tables[1]!.text()).toContain("127 VOL%");
    expect(pages[i]!.text()).not.toContain("128 VOL%");
    expect(pages[i + 1]!.text()).toContain("同号续页");
    expect(pages[i + 1]!.text()).toContain("TEST-0001");
    expect(pages[i + 1]!.text()).toContain("128 VOL%");
  }
  wrapper.unmount();
});
