import test from 'node:test';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { readFileSync, mkdtempSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, dirname } from 'node:path';
import { generate, plan, compareDrill } from './capacity.mjs';

test('WP-6.5 设计容量保留闰日和自然月，缩量分组独立', () => {
  const full = plan('design', 2024);
  assert.equal(full.days, 1096);
  assert.equal(full.readings, 1096 * 30 * 12 * 200);
  assert.equal(full.equipment, 30000);
  assert.equal(full.spares, 100000);
  assert.equal(full.orders, 10000);
  assert.equal(plan('sample', 2024).readings, 400);
  assert.throws(() => plan('unknown', 2024));
  assert.throws(() => plan('design', 2024.5));
});

test('AC-INSP-015 夹具逐路线关联、分片可重建，已有目录不覆盖', () => {
  const root = mkdtempSync(join(tmpdir(), 'eam-capacity-case-'));
  try {
    const a = generate('sample', 2024, root);
    const b = generate('sample', 2024, root);
    assert.throws(() => generate('sample', 2024, root, a.folder.slice(-36)));
    assert.equal(a.digest, b.digest);
    assert.equal(dirname(a.folder), root);
    const first = readFileSync(join(a.folder, 'manifest.json'));
    assert.equal(createHash('sha256').update(first).digest('hex'), a.digest);
    const manifest = JSON.parse(first);
    assert.equal(manifest.measured, false);
    for (const file of manifest.files) {
      const data = readFileSync(join(a.folder, file.name));
      assert.equal(data.length, file.bytes);
      assert.equal(createHash('sha256').update(data).digest('hex'), file.sha256);
      assert.equal(data.toString().trimEnd().split('\n').length, file.rows + 1);
    }
    const rows = name => readFileSync(join(a.folder, name), 'utf8').trimEnd().split('\n').slice(1).map(s => s.split(','));
    const ids = new Set(rows('equipment.csv').map(r => r[0]));
    const readings = rows('readings-2024-01.csv');
    assert.equal(readings.length, 400);
    assert.equal(new Set(readings.map(r => r[0])).size, readings.length);
    assert.ok(readings.every(r => ids.has(r[4])));
    assert.equal(new Set(readings.map(r => r[3])).size, 12);
    assert.equal(rows('photo-references.csv').length, 20);
    assert.ok(rows('orders.csv').every(r => ids.has(r[1])));
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
});

test('AC-OPS-006 独立恢复对照拒绝漏件、重复、换包、错索引及错附件', () => {
  const before = { candidate: 'a'.repeat(40), release: 'b'.repeat(64), dataset: 'c'.repeat(64),
    backupId: '20240910-0100-full', samples: [
      { key: 'F-1', record: '1'.repeat(64), index: '2'.repeat(64), file: '3'.repeat(64) },
      { key: 'F-2', record: '4'.repeat(64), index: '5'.repeat(64), file: '6'.repeat(64) },
    ] };
  const after = structuredClone(before);
  after.samples.reverse();
  assert.deepEqual(compareDrill(before, after), { compared: 2, differences: 0 });
  for (const field of ['record', 'index', 'file']) {
    const changed = structuredClone(after);
    changed.samples[0][field] = 'e'.repeat(64);
    assert.equal(compareDrill(before, changed).differences, 1);
  }
  assert.throws(() => compareDrill(before, { ...after, release: 'd'.repeat(64) }));
  assert.throws(() => compareDrill(before, { ...after, samples: [after.samples[0], after.samples[0]] }));
  assert.throws(() => compareDrill(before, { ...after, samples: [] }));
  for (const backupId of ['20240230-0200-full', '20240101-2460-incr', '20240101-0200']) {
    assert.throws(() => compareDrill({ ...before, backupId }, { ...after, backupId }));
  }
  const invalid = { ...before.samples[0], file: [before.samples[0].file] };
  assert.throws(() => compareDrill(before, { ...after, samples: [invalid] }));
  assert.equal(compareDrill(before, { ...after, samples: after.samples.slice(1) }).differences, 1);
});
