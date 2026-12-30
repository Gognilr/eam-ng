import { flushPromises, mount } from "@vue/test-utils";
import { afterEach, expect, it, vi } from "vitest";
import { inspection } from "@/api/inspection";
import PhotoEvidence from "@/modules/inspection/components/PhotoEvidence.vue";

afterEach(() => {
  vi.restoreAllMocks();
  vi.unstubAllGlobals();
});

it("切换和离开时终止旧照片请求，迟到响应不显示，已读的对象 URL 会释放", async () => {
  const create = vi.fn().mockReturnValue("blob:approved-photo");
  const revoke = vi.fn();
  vi.stubGlobal(
    "URL",
    class extends URL {
      static override createObjectURL = create;
      static override revokeObjectURL = revoke;
    },
  );
  const image = new Blob(["synthetic"], { type: "image/png" });
  let deliverOld!: (blob: Blob) => void;
  const oldRequest = new Promise<Blob>((resolve) => {
    deliverOld = resolve;
  });
  const read = vi
    .spyOn(inspection, "photo")
    .mockReturnValueOnce(oldRequest)
    .mockResolvedValueOnce(image);
  const view = mount(PhotoEvidence, { props: { fileIds: ["first", "second"] } });
  try {
    await view.get("button:nth-of-type(1)").trigger("click");
    await view.get("button:nth-of-type(2)").trigger("click");
    await flushPromises();
    expect(read.mock.calls[0]?.[1].aborted).toBe(true);
    expect(view.get("img").attributes("alt")).toBe("现场照片 2");
    deliverOld(image);
    await flushPromises();
    expect(create).toHaveBeenCalledTimes(1);
    expect(view.get("img").attributes("alt")).toBe("现场照片 2");
  } finally {
    view.unmount();
  }
  expect(revoke).toHaveBeenCalledExactlyOnceWith("blob:approved-photo");
});
