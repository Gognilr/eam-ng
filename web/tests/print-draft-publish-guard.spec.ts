import { mount } from "@vue/test-utils";
import { expect, it, vi } from "vitest";
import type { PrintVersion } from "@/api/print";
import PrintVersionEditor from "@/modules/print/components/PrintVersionEditor.vue";

it("Q-190：发布必须来自明确操作，且只在当前草稿与服务端已保存内容一致时可用", async () => {
  const saved: PrintVersion = {
    id: "test-print-version", status: "DRAFT", version: 3, versionNo: 2,
    html: "<p>原内容</p>", css: "p { color: black; }",
    sampleModel: { title: "票面样例" },
    layout: { sections: [{ title: "标题", fields: [{ path: "title", label: "标题" }] }] },
    availableActions: ["save", "publish"],
  };
  const onSave = vi.fn();
  const onPublish = vi.fn();
  const editor = mount(PrintVersionEditor, { props: { version: saved, onSave, onPublish } });
  const publish = () => editor.get<HTMLButtonElement>('button[data-action="publish"]');
  const ensureBlocked = async () => {
    expect(publish().element.disabled).toBe(true);
    expect(editor.text()).toContain("请先保存修改，再发布。");
    await publish().trigger("click");
    expect(onPublish).not.toHaveBeenCalled();
  };
  expect(publish().element.disabled).toBe(false);

  const html = editor.get('textarea[aria-label="模板 HTML"]');
  await html.setValue("<p>未保存的内容</p>");
  await ensureBlocked();
  await html.setValue(saved.html);
  const css = editor.get('textarea[aria-label="模板 CSS"]');
  await css.setValue("p { color: red; }");
  await ensureBlocked();
  await css.setValue(saved.css);
  const sample = editor.get('textarea[aria-label="示例模型"]');
  await sample.setValue('{"title":"新示例"}');
  await ensureBlocked();
  await sample.setValue(JSON.stringify(saved.sampleModel, null, 2));
  const section = editor.get('input[aria-label="分区标题"]');
  await section.setValue("新分区标题");
  await ensureBlocked();
  expect(onSave).not.toHaveBeenCalled();

  await editor.get('button[data-action="save"]').trigger("click");
  expect(onSave).toHaveBeenCalledTimes(1);
  expect(onSave.mock.calls[0]?.[0]).toMatchObject({
    version: 3, layout: { sections: [{ title: "新分区标题" }] },
  });
  await ensureBlocked(); // 保存请求发出但服务端尚未确认。
  await editor.setProps({
    version: {
      ...saved, version: 4,
      layout: { sections: [{ title: "新分区标题", fields: [{ path: "title", label: "标题" }] }] },
    },
  });
  expect(publish().element.disabled).toBe(false);
  expect(onPublish).not.toHaveBeenCalled();
  await publish().trigger("click");
  expect(onPublish).toHaveBeenCalledTimes(1);
  expect(onSave).toHaveBeenCalledTimes(1);

  await editor.setProps({ version: { ...saved, status: "PUBLISHED", availableActions: [] } });
  expect(editor.find('button[data-action="publish"]').exists()).toBe(false);
  expect(editor.findAll("button").map((button) => button.text())).toContain("预览已保存版本");
});
