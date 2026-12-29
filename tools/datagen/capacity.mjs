// 07 §4、§6。只生成虚构输入和比较脱敏摘要，不访问 EAM、数据库或文件卷。
import { createHash, randomUUID } from 'node:crypto';
import { closeSync, fsyncSync, mkdirSync, openSync, writeSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { pathToFileURL } from 'node:url';

const dayMs = 86400000;
const padded = n => String(n).padStart(2, '0');
const key = (prefix, n) => prefix + '-' + String(n).padStart(6, '0');

export function plan(profile, year) {
  if (!['design', 'sample'].includes(profile) || !Number.isInteger(year) || year < 1000 || year > 9996) {
    throw new Error('须指定 sample 或 design 和四位起始年');
  }
  const full = profile === 'design';
  const days = full ? (Date.UTC(year + 3, 0, 1) - Date.UTC(year, 0, 1)) / dayMs : 1;
  const routes = full ? 30 : 2;
  const rounds = full ? 12 : 1;
  return { profile, year, days, routes, rounds, items: 200, points: 12, photos: 10,
    equipment: full ? 30000 : 400, imports: full ? 10000 : 40,
    spares: full ? 100000 : 500, orders: full ? 10000 : 50,
    readings: days * rounds * routes * 200 };
}

// 先写分片并同步落盘，清单最后创建。中断时无完成清单，保留原目录供排查。
function output(folder, name, produce) {
  const fd = openSync(join(folder, name), 'wx', 0o600);
  const hash = createHash('sha256');
  let buffer = '';
  let bytes = 0;
  let rows = 0;
  function flush() {
    const part = Buffer.from(buffer);
    let offset = 0;
    while (offset < part.length) {
      const n = writeSync(fd, part, offset, part.length - offset);
      if (!n) throw new Error('分片写入未完成');
      offset += n;
    }
    hash.update(part);
    bytes += part.length;
    buffer = '';
  }
  try {
    produce(line => {
      buffer += line + '\n';
      rows++;
      if (buffer.length >= 256 * 1024) flush();
    });
    flush();
    fsyncSync(fd);
  } finally { closeSync(fd); }
  return { name, rows: rows - 1, bytes, sha256: hash.digest('hex') };
}

export function generate(profile, year, root = tmpdir(), id = randomUUID()) {
  const size = plan(profile, year);
  if (!/^[a-f0-9-]{36}$/.test(id)) throw new Error('夹具目录标识无效');
  const folder = join(root, 'eam-capacity-' + id);
  mkdirSync(folder, { mode: 0o700 });
  const files = [];
  function table(name, header, expected, fill) {
    const file = output(folder, name + '.csv', emit => { emit(header); fill(emit); });
    if (file.rows !== expected) throw new Error('夹具行数不符');
    files.push(file);
  }
  const equipment = (prefix, count) => emit => {
    for (let i = 1; i <= count; i++) {
      emit([key(prefix, i), key('UNIT', 1 + i % 16), key('CLASS', 1 + i % 8), 20 + i % 300].join(','));
    }
  };
  const columns = 'fixtureId,unitRef,classRef,ratedValue';
  table('equipment', columns, size.equipment, equipment('EQ', size.equipment));
  table('import', columns, size.imports, equipment('NEW', size.imports));
  table('spares', 'fixtureId,specRef', size.spares, emit => {
    for (let i = 1; i <= size.spares; i++) emit(key('SP', i) + ',' + key('SPEC', 1 + i % 1000));
  });
  table('orders', 'fixtureId,equipmentRef,spareRef,month', size.orders, emit => {
    for (let i = 0; i < size.orders; i++) {
      emit([key('WO', i + 1), key('EQ', 1 + i % size.equipment), key('SP', 1 + i % size.spares),
        year + '-' + padded(1 + i % 12)].join(','));
    }
  });
  // 照片行仅是待绑定的虚构引用。执行同步前另备实际测试照片，不写假上传结果。
  table('photo-references', 'route,round,item,photoRef', size.routes * size.photos, emit => {
    for (let route = 1; route <= size.routes; route++) {
      for (let i = 0; i < size.photos; i++) {
        emit([route, 1, 1 + i * 20, key('PHOTO', (route - 1) * size.photos + i + 1)].join(','));
      }
    }
  });
  let total = 0;
  for (let day = 0; day < size.days;) {
    const start = Date.UTC(year, 0, day + 1);
    const month = new Date(start).toISOString().slice(0, 7);
    const nextMonth = Date.UTC(Number(month.slice(0, 4)), Number(month.slice(5)), 1);
    const length = Math.min((nextMonth - start) / dayMs, size.days - day);
    table('readings-' + month, 'reading,route,round,point,equipmentRef,item,recordAt,value',
      length * size.rounds * size.routes * size.items, emit => {
        for (let n = 0; n < length; n++) {
          const date = month + '-' + padded(n + 1);
          for (let round = 1; round <= size.rounds; round++) {
            const hour = padded((round - 1) * 2);
            for (let route = 1; route <= size.routes; route++) {
              for (let item = 0; item < size.items; item++) {
                const point = 1 + Math.floor(item * size.points / size.items);
                const ref = key('EQ', 1 + ((route - 1) * size.items + item) % size.equipment);
                const at = date + 'T' + hour + ':' + padded((point - 1) * 4) + ':00+08:00';
                const value = ((total * 7 + route) % 1000) / 10;
                emit([++total, route, round, point, ref, item + 1, at, value].join(','));
              }
            }
          }
        }
      });
    day += length;
  }
  if (total !== size.readings) throw new Error('巡检分片行数不符');
  const manifest = { schema: 1, measured: false, size, files };
  const digest = output(folder, 'manifest.json', emit => emit(JSON.stringify(manifest, null, 2))).sha256;
  return { folder, digest, size, measured: false };
}

function validBackupId(value) {
  if (typeof value !== 'string' || !/^\d{8}-\d{4}-(full|incr)$/.test(value)) return false;
  const time = value.slice(0, 4) + '-' + value.slice(4, 6) + '-' + value.slice(6, 8)
    + 'T' + value.slice(9, 11) + ':' + value.slice(11, 13) + ':00.000Z';
  const date = new Date(time);
  return Number.isFinite(date.getTime()) && date.toISOString() === time;
}

function indexSamples(doc) {
  if (!/^[a-f0-9]{40}$/.test(doc.candidate) || !/^[a-f0-9]{64}$/.test(doc.release)
    || !/^[a-f0-9]{64}$/.test(doc.dataset) || !validBackupId(doc.backupId)
    || !Array.isArray(doc.samples) || !doc.samples.length) throw new Error('对照依据不全');
  const result = new Map();
  for (const sample of doc.samples) {
    if (typeof sample.key !== 'string' || !/^F-[1-9]\d*$/.test(sample.key) || result.has(sample.key)
      || !['record', 'index', 'file'].every(k => typeof sample[k] === 'string' && /^[a-f0-9]{64}$/.test(sample[k]))) {
      throw new Error('原件、索引或附件依据不完整或样本重复');
    }
    result.set(sample.key, [sample.record, sample.index, sample.file].join('/'));
  }
  return result;
}

export function compareDrill(before, after) {
  const a = indexSamples(before);
  const b = indexSamples(after);
  for (const field of ['candidate', 'release', 'dataset', 'backupId']) {
    if (typeof before[field] !== 'string' || before[field] !== after[field]) throw new Error('版本或恢复点不同');
  }
  let differences = 0;
  const keys = new Set([...a.keys(), ...b.keys()]);
  for (const k of keys) if (a.get(k) !== b.get(k)) differences++;
  return { compared: keys.size, differences };
}

if (process.argv[1] && pathToFileURL(process.argv[1]).href === import.meta.url) {
  const [, , mode, firstYear] = process.argv;
  if (mode === 'compare') {
    // 仅从隔离作业标准输入接收事先脱敏的两份摘要，不接受数据库地址或业务路径。
    const parts = [];
    let bytes = 0;
    try {
      for await (const part of process.stdin) {
        bytes += part.length;
        if (bytes > 1048576) throw new Error('对照摘要超过输入上限');
        parts.push(part);
      }
      const pair = JSON.parse(Buffer.concat(parts).toString('utf8'));
      const report = compareDrill(pair.before, pair.after);
      console.log(JSON.stringify(report));
      if (report.differences) process.exitCode = 1;
    } catch {
      console.error('对照摘要不完整或版本不一致，无法核验。');
      process.exitCode = 2;
    }
  } else {
    if (!/^\d{4}$/.test(firstYear)) throw new Error('请指定起始年');
    console.log(JSON.stringify(generate(mode, Number(firstYear))));
  }
}
