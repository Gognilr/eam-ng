import { describe, expect, it } from "vitest";
import { highlightParts } from "@/modules/search/highlight";
describe("search highlight rendering", () => {
  it("preserves only mark semantics and text, never active markup", () => {
    expect(highlightParts("阀门 <mark>焦化</mark> &lt;script&gt;")).toEqual([
      { text: "阀门 ", marked: false },
      { text: "焦化", marked: true },
      { text: " <script>", marked: false },
    ]);
    expect(highlightParts('<img src="https://invalid.example"><script>alert(1)</script>')).toEqual([
      { text: "alert(1)", marked: false },
    ]);
  });
});
