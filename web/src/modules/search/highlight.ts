export function highlightParts(source: string): Array<{ text: string; marked: boolean }> {
  const template = document.createElement("template");
  template.innerHTML = source;
  const parts: Array<{ text: string; marked: boolean }> = [];
  function visit(node: Node, marked: boolean): void {
    if (node.nodeType === Node.TEXT_NODE) {
      const text = node.textContent ?? "";
      if (text) parts.push({ text, marked });
    } else {
      const highlight = marked || (node instanceof Element && node.tagName === "MARK");
      node.childNodes.forEach((child) => visit(child, highlight));
    }
  }
  template.content.childNodes.forEach((node) => visit(node, false));
  return parts;
}
