import { describe, expect, it, vi } from "vitest";
import { mount } from "@vue/test-utils";
import PageList from "@/components/PageList/PageList.vue";
import SearchForm from "@/components/SearchForm/SearchForm.vue";
import DataTable from "@/components/DataTable/DataTable.vue";

describe("WP-1.16 shared list components", () => {
  it("provides a page heading, slots, and server-driven pagination", async () => {
    const onPageChange = vi.fn();
    const wrapper = mount(PageList, {
      props: { title: "全文检索", page: 1, pageSize: 10, total: 21 },
      slots: { filters: "查询条件", toolbar: "工具", default: "表格内容" },
      attrs: { onPageChange },
    });

    expect(wrapper.get("h1").text()).toBe("全文检索");
    expect(wrapper.text()).toContain("查询条件");
    expect(wrapper.text()).toContain("表格内容");
    await wrapper.get('[aria-label="下一页"]').trigger("click");
    expect(onPageChange).toHaveBeenCalledWith(2);
  });

  it("submits configured search fields without deciding result scope", async () => {
    const onSubmit = vi.fn();
    const wrapper = mount(SearchForm, {
      props: {
        modelValue: { query: "", types: "" },
        fields: [
          { key: "query", label: "检索词", placeholder: "输入检索词" },
          { key: "types", label: "单据类型", placeholder: "类型编码", advanced: true },
        ],
      },
      attrs: { onSubmit },
    });

    await wrapper.get('input[aria-label="检索词"]').setValue("机械密封");
    await wrapper.get('input[aria-label="单据类型"]').setValue("DOC");
    await wrapper.get("form").trigger("submit");
    expect(onSubmit).toHaveBeenCalledWith({ query: "机械密封", types: "DOC" });
  });

  it("emits sort and export requests to the owning module", async () => {
    const onSortChange = vi.fn();
    const onExport = vi.fn();
    const wrapper = mount(DataTable, {
      props: {
        columns: [
          { key: "docNo", label: "单号", sortable: true },
          { key: "title", label: "标题" },
        ],
        rows: [{ docNo: "WO-001", title: "密封检查" }],
        exportable: true,
      },
      attrs: { onSortChange, onExport },
    });

    expect(wrapper.text()).toContain("WO-001");
    await wrapper.get('button[aria-label="按单号排序"]').trigger("click");
    await wrapper.get('button[aria-label="导出当前结果"]').trigger("click");
    expect(onSortChange).toHaveBeenCalledWith({ key: "docNo", order: "ascending" });
    expect(onExport).toHaveBeenCalledTimes(1);
  });
});
