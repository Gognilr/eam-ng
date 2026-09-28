// seed-consistency：默认配置包一致性检查（09 第 2.3 节）。
// WP-0.2 搭框架：读取配置包、校验格式和 manifest、按 Schema 校验、逐条运行已登记的检查规则。
// 需要模块清单（权限点、事件、单据类型）的规则在 WP-1.0 及批次 1 中逐条补齐（见 RULES 中 pending 的项）。
import { cli, err, isMain, result } from './lib/repo.mjs';
import { validate } from './lib/json-schema.mjs';

export const name = 'seed-consistency';

export const SEED_DIR = 'server/src/main/resources/db/seed/default';
export const SCHEMA_DIR = 'server/src/main/resources/db/seed/schema';

/** 读取配置包：{ manifest, parts: Map<部分, [{file, items}]> }，格式问题记入 errors。 */
export function loadSeed(ctx, errors) {
  const prefix = `${SEED_DIR}/`;
  const files = ctx.files().filter((f) => f.startsWith(prefix) && f.endsWith('.json'));
  const seed = { manifest: null, parts: new Map(), files: [] };
  for (const file of files) {
    let data;
    try {
      data = JSON.parse(ctx.read(file));
    } catch (e) {
      errors.push(err(file, 0, `不是合法的 JSON：${e.message}`));
      continue;
    }
    const rel = file.slice(prefix.length);
    if (rel === 'manifest.json') {
      seed.manifest = data;
      continue;
    }
    const part = rel.split('/')[0];
    if (!Array.isArray(data)) {
      errors.push(err(file, 0, '配置文件应为 ConfigItem 数组（09 第 2.1 节）'));
      continue;
    }
    const codes = new Set();
    data.forEach((item, i) => {
      if (!item || typeof item !== 'object' || typeof item.code !== 'string' || !item.code) {
        errors.push(err(file, 0, `第 ${i + 1} 项缺少编码 code`));
      } else if (codes.has(item.code)) errors.push(err(file, 0, `编码 ${item.code} 重复`));
      else codes.add(item.code);
      if (item && (typeof item.content !== 'object' || item.content === null || Array.isArray(item.content))) {
        errors.push(err(file, 0, `第 ${i + 1} 项（${item?.code ?? '?'}）缺少 content 对象`));
      }
    });
    const list = seed.parts.get(part) ?? [];
    list.push({ file, rel, items: data });
    seed.parts.set(part, list);
    seed.files.push(file);
  }
  return seed;
}

export function items(seed, part) {
  return (seed.parts.get(part) ?? []).flatMap((f) => f.items.map((item) => ({ ...item, file: f.file, rel: f.rel })));
}

// 检查规则（09 第 2.3 节）。pending 的规则需要模块清单，在对应工作包中实现。
export const RULES = [
  {
    id: 'rule-fallback',
    title: '规则集缺少兜底行',
    run(seed) {
      const errors = [];
      for (const it of items(seed, 'rule')) {
        const rows = it.content?.rows;
        if (!Array.isArray(rows) || !rows.length) {
          errors.push(err(it.file, 0, `规则集 ${it.code} 没有规则行`));
          continue;
        }
        const last = rows[rows.length - 1];
        if (JSON.stringify(last?.condition) !== JSON.stringify({ always: true })) {
          errors.push(err(it.file, 0, `规则集 ${it.code} 的最后一行不是兜底行 {"always": true}（P2 1.3 节）`));
        }
      }
      return errors;
    },
  },
  { id: 'dict-ref', title: '引用的字典类型、builtin 字典项不存在', pending: 'WP-1.5' },
  { id: 'rule-output-type', title: '规则集输出字段类型与规则集类型定义不符；引用的流程、组织类型、标签、职务、资格类型不存在', pending: 'WP-1.7' },
  { id: 'flow-ref', title: '审批流引用了不存在的组织类型、标签、职务、资格类型；没有兜底审批人', pending: 'WP-1.9' },
  { id: 'notify-event', title: '通知规则的事件编码不在模块清单声明的事件中', pending: 'WP-1.11' },
  { id: 'number-rule', title: '需要编号的单据类型没有编码规则', pending: 'WP-1.5' },
  { id: 'signature-policy', title: '代码中使用的签名用途没有策略', pending: 'WP-1.12' },
  { id: 'role-permission', title: '角色模板的权限点不在任何模块清单中', pending: 'WP-1.5' },
];

function checkManifest(seed, errors) {
  const file = `${SEED_DIR}/manifest.json`;
  const m = seed.manifest;
  if (!m) return errors.push(err(file, 0, '缺少 manifest.json'));
  if (typeof m.seedVersion !== 'string' || !/^\d+\.\d+\.\d+$/.test(m.seedVersion)) {
    errors.push(err(file, 0, 'seedVersion 应为 主.次.补丁 格式的版本号'));
  }
  const counts = m.counts ?? {};
  const parts = new Set([...seed.parts.keys(), ...Object.keys(counts)]);
  for (const part of parts) {
    const actual = items(seed, part).length;
    if (counts[part] !== actual) errors.push(err(file, 0, `counts.${part} 为 ${counts[part] ?? '缺失'}，实际 ${actual} 项`));
  }
}

function checkSchemas(ctx, seed, errors) {
  for (const [part, list] of seed.parts) {
    const schemaFile = `${SCHEMA_DIR}/${part}.schema.json`;
    if (!ctx.exists(schemaFile)) {
      errors.push(err(list[0].file, 0, `部分“${part}”没有 JSON Schema（${schemaFile}，09 第 2.1 节）`));
      continue;
    }
    const schema = JSON.parse(ctx.read(schemaFile));
    for (const f of list) for (const e of validate(schema, f.items)) errors.push(err(f.file, 0, e));
  }
}

export function run(ctx) {
  const errors = [];
  if (!ctx.files().some((f) => f.startsWith(`${SEED_DIR}/`))) {
    return result([], ['默认配置包尚未建立（server/src/main/resources/db/seed/default/）', ...pendingNotes()]);
  }
  const seed = loadSeed(ctx, errors);
  checkManifest(seed, errors);
  checkSchemas(ctx, seed, errors);
  for (const rule of RULES.filter((r) => r.run)) errors.push(...rule.run(seed, ctx));
  const notes = [`配置文件 ${seed.files.length} 个：${[...seed.parts.keys()].map((p) => `${p} ${items(seed, p).length}`).join('，')}`, ...pendingNotes()];
  return result(errors, notes);
}

function pendingNotes() {
  return RULES.filter((r) => r.pending).map((r) => `待实现（${r.pending}）：${r.title}`);
}

if (isMain(import.meta.url)) await cli({ name, run });
