// agents-sync：AGENTS.md 与 CLAUDE.md 内容相同，且与 10-AGENTS模板第 2 节的正文一致（10-AGENTS模板开头的说明）。
import { cli, err, isMain, result } from './lib/repo.mjs';

export const name = 'agents-sync';

const TEMPLATE = 'docs/开发规划/10-AGENTS模板.md';

/** 取模板第 2 节 ````markdown 围栏中的正文。 */
export function templateBody(text) {
  const m = text.replace(/\r\n/g, '\n').match(/\n````markdown\n([\s\S]*?)\n````\n/);
  return m ? `${m[1]}\n` : null;
}

export function run(ctx) {
  const errors = [];
  for (const f of ['AGENTS.md', 'CLAUDE.md']) if (!ctx.exists(f)) errors.push(err(f, 0, '文件不存在'));
  if (errors.length) return result(errors);

  const agents = ctx.read('AGENTS.md');
  if (agents !== ctx.read('CLAUDE.md')) errors.push(err('CLAUDE.md', 0, 'CLAUDE.md 与 AGENTS.md 内容不同'));

  if (!ctx.exists(TEMPLATE)) errors.push(err(TEMPLATE, 0, '模板文件不存在'));
  else {
    const body = templateBody(ctx.read(TEMPLATE));
    if (!body) errors.push(err(TEMPLATE, 0, '模板中找不到 ````markdown 正文'));
    else if (body !== agents.replace(/\r\n/g, '\n')) {
      errors.push(err('AGENTS.md', 0, 'AGENTS.md 与 10-AGENTS模板第 2 节的正文不一致（先改模板，再同步 AGENTS.md 和 CLAUDE.md）'));
    }
  }
  return result(errors);
}

if (isMain(import.meta.url)) await cli({ name, run });
