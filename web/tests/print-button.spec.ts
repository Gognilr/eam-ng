import { mount, flushPromises } from "@vue/test-utils";
import { describe, expect, it, vi } from "vitest";
import PrintButton from "@/components/PrintButton.vue";
import { availablePrintTemplates, createPrintPdf, getPrintJob } from "@/api/print";
import { downloadFile } from "@/api/client";
vi.mock("@/api/print", () => ({
  availablePrintTemplates: vi.fn(),
  createPrintPdf: vi.fn(),
  getPrintJob: vi.fn(),
  renderPrintHtml: vi.fn(),
}));
vi.mock("@/api/client", () => ({ downloadFile: vi.fn() }));
describe("shared print button", () => {
  it("does not restore an old result after the print dialog closes", async () => {
    vi.mocked(availablePrintTemplates).mockResolvedValue([{ code: "CONTROLLED" }]);
    vi.mocked(createPrintPdf).mockResolvedValue({ id: "old-job", status: "RUNNING" });
    let finish!: (value: Awaited<ReturnType<typeof getPrintJob>>) => void;
    vi.mocked(getPrintJob).mockImplementationOnce(
      () => new Promise((resolve) => { finish = resolve; }),
    );
    const wrapper = mount(PrintButton, {
      props: { docType: "DEMO_REQ", docIds: ["controlled-doc"] },
    });
    await wrapper.get('[data-action="open-print"]').trigger("click");
    await flushPromises();
    await wrapper.get('[data-action="create-pdf"]').trigger("click");
    await flushPromises();
    await wrapper.get('[aria-label="关闭打印"]').trigger("click");
    finish({ id: "old-job", status: "DONE", fileId: "old-file" });
    await flushPromises();
    expect(wrapper.find('[data-action="download-pdf"]').exists()).toBe(false);
    wrapper.unmount();
  });
  it("uses the selected server template and downloads only a server-issued result file", async () => {
    vi.mocked(availablePrintTemplates).mockResolvedValue([
      { code: "CONTROLLED", name: "受控模板" },
    ]);
    vi.mocked(createPrintPdf).mockResolvedValue({ id: "controlled-job", status: "RUNNING" });
    vi.mocked(getPrintJob).mockResolvedValue({
      id: "controlled-job",
      status: "DONE",
      fileId: "controlled-file",
    });
    const wrapper = mount(PrintButton, {
      props: { docType: "DEMO_REQ", docIds: ["controlled-doc"] },
    });
    await wrapper.get('[data-action="open-print"]').trigger("click");
    await flushPromises();
    await wrapper.get('[data-action="create-pdf"]').trigger("click");
    await flushPromises();
    expect(createPrintPdf).toHaveBeenCalledWith("CONTROLLED", ["controlled-doc"]);
    await wrapper.get('[data-action="download-pdf"]').trigger("click");
    await flushPromises();
    expect(downloadFile).toHaveBeenCalledWith(
      "/api/v1/file/files/controlled-file/content",
      "print.pdf",
    );
    wrapper.unmount();
  });
});
