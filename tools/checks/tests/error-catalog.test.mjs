import assert from 'node:assert/strict';
import { test } from 'node:test';
import { CATALOG, collect, render, run } from '../error-catalog.mjs';
import { JAVA_MAIN, makeRepo, messages } from './helpers.mjs';

const demoErrors = (codes) => `package com.plant.eam.demo.domain;
public enum DemoErrors implements ErrorCode {
${codes.map(([n, c]) => `    ${n}("${c}", "消息；含分号")`).join(',\n')};
    private final String code;
}`;

const commonErrors = `package com.plant.eam.common.error;
public enum CommonErrors implements ErrorCode {
    NOT_FOUND("COMMON-404", "资源不存在"),
    SCOPE("COMMON-403-SCOPE", "不在数据范围内");
}`;

function repoWith(files) {
  const ctx = makeRepo(files);
  const { entries } = collect(ctx);
  ctx.write(CATALOG, render(entries));
  return ctx;
}

test('编号唯一、前缀正确、目录最新时通过', () => {
  const ctx = repoWith({
    [`${JAVA_MAIN}/demo/domain/DemoErrors.java`]: demoErrors([['NOT_IN_STATE', 'DEMO-001'], ['NO_FLOW', 'DEMO-002']]),
    [`${JAVA_MAIN}/common/error/CommonErrors.java`]: commonErrors,
  });
  const r = run(ctx);
  assert.deepEqual(messages(r), []);
  assert.match(ctx.read(CATALOG), /\| DEMO-002 \| demo \| DemoErrors\.NO_FLOW \| 消息；含分号 \|/);
});

test('仅放行 Q-142 登记的 P3 文件离线错误码', () => {
  const ctx = repoWith({
    [`${JAVA_MAIN}/file/domain/FileErrors.java`]: `package com.plant.eam.file.domain;
public enum FileErrors implements ErrorCode {
    ARCHIVED_OFFLINE("FILE-ARCHIVED-OFFLINE", "原图已归档"),
    OTHER_SPECIAL("FILE-OFFLINE-OTHER", "其他错误");
}`,
  });
  const m = messages(run(ctx)).join('\n');
  assert.doesNotMatch(m, /FILE-ARCHIVED-OFFLINE 不符合格式/);
  assert.match(m, /FILE-OFFLINE-OTHER 不符合格式/);
});

test('前缀与模块不一致、格式错误、重复、不在 domain 包', () => {
  const ctx = repoWith({
    [`${JAVA_MAIN}/demo/domain/DemoErrors.java`]: demoErrors([['A', 'MAINT-001'], ['B', 'DEMO-01'], ['C', 'DEMO-003'], ['D', 'DEMO-003']]),
    [`${JAVA_MAIN}/lifecycle/app/LcErrors.java`]: 'public enum LcErrors implements ErrorCode { X("LC-001", "x"); }',
  });
  const m = messages(run(ctx)).join('\n');
  assert.match(m, /MAINT-001 不符合格式 DEMO-三位数字/);
  assert.match(m, /DEMO-01 不符合格式/);
  assert.match(m, /DEMO-003 重复/);
  assert.match(m, /LcErrors 应放在模块的 domain 包中/);
});

test('目录与代码不一致（新增错误码后没有重新生成）', () => {
  const ctx = repoWith({ [`${JAVA_MAIN}/demo/domain/DemoErrors.java`]: demoErrors([['A', 'DEMO-001']]) });
  ctx.write(`${JAVA_MAIN}/demo/domain/DemoErrors.java`, demoErrors([['A', 'DEMO-001'], ['B', 'DEMO-002']]));
  assert.match(messages(run(ctx)).join('\n'), /错误码目录与代码不一致/);
});

test('--write 重新生成后通过', () => {
  const ctx = makeRepo({ [`${JAVA_MAIN}/approval/domain/ApvErrors.java`]: 'public enum ApvErrors implements ErrorCode { X("APV-001", "x"); }' });
  run(ctx, { argv: ['--write'] });
  assert.deepEqual(messages(run(ctx)), []);
});
