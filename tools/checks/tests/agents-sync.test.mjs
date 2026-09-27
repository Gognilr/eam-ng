import assert from 'node:assert/strict';
import { test } from 'node:test';
import { run } from '../agents-sync.mjs';
import { makeRepo, messages } from './helpers.mjs';

const BODY = '# AGENTS.md — 新 EAM 系统开发约定\n\n红线……\n';
const TEMPLATE = `# 10 AGENTS 模板\n\n## 2. 模板正文\n\n\`\`\`\`markdown\n${BODY}\`\`\`\`\n\n## 3. 配套文件\n`;
const T = 'docs/开发规划/10-AGENTS模板.md';

test('三者一致时通过', () => {
  assert.deepEqual(messages(run(makeRepo({ 'AGENTS.md': BODY, 'CLAUDE.md': BODY, [T]: TEMPLATE }))), []);
});

test('CLAUDE.md 与 AGENTS.md 不同', () => {
  const r = run(makeRepo({ 'AGENTS.md': BODY, 'CLAUDE.md': `${BODY}多一行\n`, [T]: TEMPLATE }));
  assert.match(messages(r).join('\n'), /CLAUDE\.md 与 AGENTS\.md 内容不同/);
});

test('AGENTS.md 被直接修改，与模板不一致', () => {
  const edited = `${BODY}新增约定\n`;
  const r = run(makeRepo({ 'AGENTS.md': edited, 'CLAUDE.md': edited, [T]: TEMPLATE }));
  assert.match(messages(r).join('\n'), /与 10-AGENTS模板第 2 节的正文不一致/);
});

test('缺少 CLAUDE.md', () => {
  assert.match(messages(run(makeRepo({ 'AGENTS.md': BODY, [T]: TEMPLATE }))).join('\n'), /CLAUDE\.md:0 文件不存在/);
});
