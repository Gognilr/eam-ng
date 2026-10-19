// seed-consistency：默认配置包一致性检查（09 第 2.3 节）。
// WP-0.2 搭框架：读取配置包、校验格式和 manifest、按 Schema 校验、逐条运行已登记的检查规则。
// 需要模块清单（权限点、事件、单据类型）的规则在 WP-1.0 及批次 1 中逐条补齐（见 RULES 中 pending 的项）。
import { cli, err, isMain, lineOf, mask, result } from './lib/repo.mjs';
import { validate } from './lib/json-schema.mjs';

export const name = 'seed-consistency';

export const SEED_DIR = 'server/src/main/resources/db/seed/default';
export const SCHEMA_DIR = 'server/src/main/resources/db/seed/schema';

/** 读取配置包：{ manifest, parts: Map<部分, [{file, items}]> }，格式问题记入 errors。 */
export function loadSeed(ctx, errors) {
  const prefix = `${SEED_DIR}/`;
  const files = ctx.files().filter((f) => f.startsWith(prefix) && f.endsWith('.json'));
  const seed = { manifest: null, parts: new Map(), files: [], bootstrap: null };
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
    if (rel === 'authz/initial-administrator.json') {
      seed.bootstrap = { file, data };
      seed.files.push(file);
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
  { id: 'dict-ref', title: '引用的字典类型、builtin 字典项不存在', run: checkDictionaryReferences },
  { id: 'rule-output-type', title: '规则集输出键、字段类型、多值声明和兜底必填值与规则集类型定义不符', run: checkRuleOutputTypes },
  { id: 'rule-output-ref', title: '规则输出引用的审批流不存在', run: checkRuleOutputReferences },
  { id: 'flow-ref', title: '审批流引用了不存在的组织类型、标签、职务、资格类型；没有兜底审批人', run: checkApprovalFlowReferences },
  { id: 'notify-event', title: '通知规则的事件编码不在模块清单声明的事件中', run: checkNotifyEventReferences },
  { id: 'number-rule', title: '需要编号的单据类型没有编码规则', run: checkNumberRules },
  { id: 'signature-policy', title: '签名策略与用途及初始化文档不一致', run: checkSignaturePolicies },
  { id: 'role-permission', title: '角色模板的权限点不在任何模块清单中', pending: 'Q-084 后续 authz 接入工作包' },
];

function checkSignaturePolicies(seed, ctx) {
  const errors = [];
  const policies = items(seed, 'audit');
  const byKey = new Map();
  for (const item of policies) {
    const key = `${item.code}@${item.content?.docType ?? ''}`;
    if (byKey.has(key)) errors.push(err(item.file, 0, `签名策略 ${key} 重复`));
    byKey.set(key, item);
  }
  const spec = 'docs/开发规划/09-初始化数据与默认配置.md';
  if (ctx.files().includes(spec)) {
    const section = ctx.read(spec).split('## 10.')[1]?.split('## 11.')[0] ?? '';
    for (const match of section.matchAll(/\|\s*`([A-Z][A-Z0-9_]*)`\s*\|[^\n]*?\|\s*`(SESSION|REAUTH|REAUTH_INK)`\s*\|\s*([^|]+)\|/g)) {
      const item = byKey.get(`${match[1]}@`);
      if (!item) errors.push(err(spec, 0, `签名策略 ${match[1]} 缺少默认配置`));
      else if (item.content.level !== match[2] || item.content.allowSample !== (match[3].trim() === '是')) errors.push(err(item.file, 0, `签名策略 ${match[1]} 的级别或签名样设置与 09 第 10 节不一致`));
    }
  }
  for (const file of ctx.files().filter(f => f.startsWith('server/src/main/java/') && f.endsWith('.java'))) {
    for (const call of javaCalls(ctx.read(file), 'SignRequest')) {
      const purpose = javaString(call.args[2]);
      if (purpose && !policies.some(p => p.code === purpose)) errors.push(err(file, 0, `签名用途 ${purpose} 没有策略`));
    }
  }
  return errors;
}

function checkNotifyEventReferences(seed, ctx) {
  const events = new Set();
  const sourceFiles = ctx.files().filter(
    (file) => file.startsWith('server/src/main/java/com/plant/eam/') && file.endsWith('.java'),
  );
  for (const file of sourceFiles) {
    const source = ctx.read(file);
    for (const call of javaCalls(source, 'ModuleNotifyEventDef')) {
      const eventCode = javaString(call.args[0]);
      if (eventCode) events.add(eventCode);
    }
  }

  const errors = [];
  for (const item of items(seed, 'notify')) {
    if (item.rel !== 'notify/rules.json') continue;
    const eventCode = item.content?.eventCode;
    if (typeof eventCode !== 'string' || !events.has(eventCode)) {
      errors.push(err(
        item.file,
        0,
        `通知规则 ${item.code} 的事件编码 ${typeof eventCode === 'string' ? eventCode : '(缺失)'} 不在模块清单声明中`,
      ));
    }
  }
  return errors;
}

function checkManifest(seed, errors) {
  const file = `${SEED_DIR}/manifest.json`;
  const m = seed.manifest;
  if (!m) return errors.push(err(file, 0, '缺少 manifest.json'));
  if (typeof m.seedVersion !== 'string' || !/^\d+\.\d+\.\d+$/.test(m.seedVersion)) {
    errors.push(err(file, 0, 'seedVersion 应为 主.次.补丁 格式的版本号'));
  }
  const counts = m.counts ?? {};
  const parts = new Set([...seed.parts.keys(), ...Object.keys(counts), ...(seed.bootstrap ? ['authz'] : [])]);
  for (const part of parts) {
    const actual = items(seed, part).length + (part === 'authz' && seed.bootstrap ? 1 : 0);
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
  checkBootstrapSeed(ctx, seed, errors);
  checkSchemas(ctx, seed, errors);
  for (const rule of RULES.filter((r) => r.run)) errors.push(...rule.run(seed, ctx));
  const notes = [...(seed.bootstrap ? ['一次性引导权限种子 authz 1 项（专用校验）'] : []), `配置文件 ${seed.files.length} 个：${[...seed.parts.keys()].map((p) => `${p} ${items(seed, p).length}`).join('，')}`, ...pendingNotes()];
  return result(errors, notes);
}

function pendingNotes() {
  return RULES.filter((r) => r.pending).map((r) => `待实现（${r.pending}）：${r.title}`);
}

function checkDictionaryReferences(seed, ctx) {
  const errors = [];
  const dictionaryItems = new Map();
  const dictionaryTypes = new Set();
  const declaredBuiltinItems = new Map();
  for (const item of items(seed, 'config')) {
    if (!item.rel.startsWith('config/dict/')) continue;
    const typeCode = item.content?.typeCode;
    const itemCode = item.content?.code;
    if (typeof typeCode !== 'string' || typeof itemCode !== 'string') continue;
    dictionaryTypes.add(typeCode);
    const typeItems = dictionaryItems.get(typeCode) ?? new Map();
    typeItems.set(itemCode, { builtin: item.content.builtin === true, file: item.file });
    dictionaryItems.set(typeCode, typeItems);
    if (item.code !== `${typeCode}/${itemCode}`) {
      errors.push(err(item.file, 0, `字典自然键应为 ${typeCode}/${itemCode}`));
    }
  }

  const sourceFiles = ctx.files().filter(
    (file) => file.startsWith('server/src/main/java/com/plant/eam/') && file.endsWith('.java'),
  );
  const references = [];
  const ruleTypes = new Map();
  for (const file of sourceFiles) {
    const source = ctx.read(file);
    for (const call of javaCalls(source, 'ModuleDictionaryTypeDef')) {
      const typeCode = javaString(call.args[0]);
      if (!typeCode) continue;
      dictionaryTypes.add(typeCode);
      const builtins = declaredBuiltinItems.get(typeCode) ?? new Set();
      for (const item of javaCalls(call.args[5] ?? '', 'ModuleDictionaryItemDef')) {
        const itemCode = javaString(item.args[0]);
        if (itemCode) builtins.add(itemCode);
      }
      declaredBuiltinItems.set(typeCode, builtins);
    }
    for (const call of javaCalls(source, 'ImportColumn')) {
      addDictionaryType(references, call.args[5], file, source, call.index, '导入列');
    }
    for (const call of javaCalls(source, 'ImportParam')) {
      addDictionaryType(references, call.args[4], file, source, call.index, '导入参数');
    }
    for (const call of javaCalls(source, 'ModuleRuleSetTypeDef')) {
      const code = javaString(call.args[0]);
      if (code == null) continue;
      const facts = javaCalls(call.args[3] ?? '', 'ModuleRuleFactDef')
        .map((fact) => ({ key: javaString(fact.args[0]), dictType: javaString(fact.args[3]) }))
        .filter((fact) => fact.key && fact.dictType);
      const outputs = javaCalls(call.args[4] ?? '', 'ModuleRuleOutputDef')
        .map((output) => ({ key: javaString(output.args[0]), dictType: javaString(output.args[4]) }))
        .filter((output) => output.key && output.dictType);
      facts.forEach((fact) => references.push({
        typeCode: fact.dictType,
        file,
        line: lineOf(source, call.index),
        kind: `规则集 ${code} 的事实 ${fact.key}`,
      }));
      outputs.forEach((output) => references.push({
        typeCode: output.dictType,
        file,
        line: lineOf(source, call.index),
        kind: `规则集 ${code} 的输出 ${output.key}`,
      }));
      ruleTypes.set(code, { facts, outputs, file, line: lineOf(source, call.index) });
    }
    for (const call of dictionaryItemCalls(source)) {
      references.push({
        typeCode: javaString(call.args[0]),
        itemCode: javaString(call.args[1]),
        file,
        line: lineOf(source, call.index),
        kind: '代码固定引用的内置字典项',
        builtin: true,
      });
    }
  }

  for (const reference of references) {
    if (!reference.typeCode) continue;
    if (!dictionaryTypes.has(reference.typeCode)) {
      errors.push(err(
        reference.file,
        reference.line,
        `${reference.kind}引用的字典类型 ${reference.typeCode} 不在默认配置包中`,
      ));
    }
    if (reference.itemCode) {
      const found = dictionaryItems.get(reference.typeCode)?.get(reference.itemCode);
      const declaredBuiltin = declaredBuiltinItems.get(reference.typeCode)?.has(reference.itemCode) === true;
      const itemExists = found != null || declaredBuiltin;
      const itemIsBuiltin = declaredBuiltin || found?.builtin === true;
      if (!itemExists || (reference.builtin && !itemIsBuiltin)) {
        errors.push(err(
          reference.file,
          reference.line,
          `${reference.kind} ${reference.typeCode}/${reference.itemCode} 不存在或未标记 builtin`,
        ));
      }
    }
  }

  for (const item of items(seed, 'rule')) {
    const type = ruleTypes.get(item.code);
    if (!type) continue;
    for (const row of item.content?.rows ?? []) {
      for (const fact of type.facts) {
        for (const value of conditionValues(row.condition, fact.key)) {
          checkSeedDictionaryItem(errors, item, fact.dictType, value, `规则集 ${item.code} 的事实 ${fact.key}`, dictionaryItems, declaredBuiltinItems);
        }
      }
      for (const output of type.outputs) {
        const value = row.outputs?.[output.key];
        for (const code of stringValues(value)) {
          checkSeedDictionaryItem(errors, item, output.dictType, code, `规则集 ${item.code} 的输出 ${output.key}`, dictionaryItems, declaredBuiltinItems);
        }
      }
    }
  }
  return errors;
}

function checkRuleOutputTypes(seed, ctx) {
  const errors = [];
  const types = ruleSetTypeDefinitions(ctx);

  for (const item of items(seed, 'rule')) {
    const type = types.get(item.code);
    if (!type) {
      errors.push(err(item.file, 0, `规则集 ${item.code} 未在模块清单声明类型`));
      continue;
    }
    const outputsByKey = new Map(type.outputs.map((output) => [output.key, output]));
    const rows = item.content?.rows;
    if (!Array.isArray(rows)) continue;
    rows.forEach((row, index) => {
      const values = row?.outputs;
      if (!values || typeof values !== 'object' || Array.isArray(values)) {
        errors.push(err(item.file, 0, `规则集 ${item.code} 第 ${index + 1} 行输出必须是对象`));
        return;
      }
      for (const key of Object.keys(values)) {
        const definition = outputsByKey.get(key);
        if (!definition) {
          errors.push(err(item.file, 0, `规则集 ${item.code} 第 ${index + 1} 行输出键 ${key} 未在规则集类型中声明`));
          continue;
        }
        const value = values[key];
        const valid = definition.multiple
          ? Array.isArray(value) && value.every((entry) => matchesRuleOutputType(definition.type, entry))
          : matchesRuleOutputType(definition.type, value);
        if (!valid) {
          let reason;
          if (definition.type === 'JSON') reason = '没有可验证的 JSON Schema（Q-107）';
          else if (definition.type === 'APPROVER_SPEC') reason = '结构尚未明确（Q-110）';
          else reason = `与声明类型 ${definition.type ?? '未知'} 不符`;
          errors.push(err(item.file, 0, `规则集 ${item.code} 第 ${index + 1} 行输出 ${key} ${reason}`));
        }
      }

      const isFallback = JSON.stringify(row?.condition) === JSON.stringify({ always: true });
      if (isFallback) {
        for (const output of type.outputs) {
          if (output.required && !Object.hasOwn(values, output.key)) {
            errors.push(err(item.file, 0, `规则集 ${item.code} 兜底行缺少必填输出 ${output.key}`));
          }
        }
      }
    });
  }
  return errors;
}

function ruleSetTypeDefinitions(ctx) {
  const types = new Map();
  const sourceFiles = ctx.files().filter(
    (file) => file.startsWith('server/src/main/java/com/plant/eam/') && file.endsWith('.java'),
  );
  for (const file of sourceFiles) {
    const source = ctx.read(file);
    for (const call of javaCalls(source, 'ModuleRuleSetTypeDef')) {
      const code = javaString(call.args[0]);
      if (!code) continue;
      const outputs = javaCalls(call.args[4] ?? '', 'ModuleRuleOutputDef').map((output) => ({
        key: javaString(output.args[0]),
        type: javaEnum(output.args[2], 'RuleOutputType'),
        required: javaBoolean(output.args[3]),
        dictType: javaString(output.args[4]),
        multiple: javaBoolean(output.args[5]),
      })).filter((output) => output.key);
      types.set(code, { outputs, file, line: lineOf(source, call.index) });
    }
  }
  return types;
}

function checkRuleOutputReferences(seed, ctx) {
  const errors = [];
  const flowCodes = new Set(
    items(seed, 'approval')
      .map((item) => item.content?.flowCode)
      .filter((code) => typeof code === 'string'),
  );
  const types = ruleSetTypeDefinitions(ctx);
  for (const item of items(seed, 'rule')) {
    const type = types.get(item.code);
    if (!type) continue;
    const rows = item.content?.rows;
    if (!Array.isArray(rows)) continue;
    for (const [rowIndex, row] of rows.entries()) {
      for (const output of type.outputs) {
        const codes = stringValues(row?.outputs?.[output.key]);
        if (output.type === 'FLOW_CODE') {
          for (const code of codes) {
            if (!flowCodes.has(code)) {
              errors.push(err(item.file, 0, `规则集 ${item.code} 第 ${rowIndex + 1} 行输出 ${output.key} 引用的审批流 ${code} 不存在`));
            }
          }
        }
      }
    }
  }
  return errors;
}

function checkApprovalFlowReferences(seed) {
  const errors = [];
  const catalogCodes = new Map([
    ['orgType', new Set(items(seed, 'org').filter((item) => item.rel === 'org/org-types.json').map((item) => item.code))],
    ['orgTag', new Set(items(seed, 'org').filter((item) => item.rel === 'org/org-tags.json').map((item) => item.code))],
    ['dutyCode', new Set(items(seed, 'org').filter((item) => item.rel === 'org/duties.json').map((item) => item.code))],
    ['qualType', new Set(items(seed, 'org').filter((item) => item.rel === 'org/qualification-types.json').map((item) => item.code))],
  ]);
  const labels = new Map([
    ['orgType', '组织类型'],
    ['orgTag', '组织标签'],
    ['dutyCode', '职务'],
    ['qualType', '资格类型'],
  ]);

  for (const flow of items(seed, 'approval')) {
    const flowCode = flow.content?.flowCode;
    if (flowCode !== flow.code) {
      errors.push(err(flow.file, 0, `审批流配置编码 ${flow.code} 与 content.flowCode ${flowCode ?? '缺失'} 不一致`));
    }
    const nodes = flow.content?.nodes;
    if (!Array.isArray(nodes)) continue;
    for (const [nodeIndex, node] of nodes.entries()) {
      const nodeLabel = `审批流 ${flow.code} 节点 ${node?.nodeCode ?? nodeIndex + 1}`;
      if (!Array.isArray(node?.approvers) || node.approvers.length === 0) {
        errors.push(err(flow.file, 0, `${nodeLabel} 没有审批人策略`));
      }
      if (!Array.isArray(node?.fallback) || node.fallback.length === 0) {
        errors.push(err(flow.file, 0, `${nodeLabel} 没有兜底审批人策略`));
      }
      const strategies = [node?.approvers, node?.fallback, node?.cc]
        .filter(Array.isArray)
        .flat();
      for (const strategy of strategies) {
        const references = [];
        switch (strategy?.type) {
          case 'TERRITORY_DUTY':
            references.push(['orgType', strategy.orgType], ['dutyCode', strategy.dutyCode]);
            break;
          case 'SPECIALTY_ENGINEER':
            references.push(['orgTag', strategy.orgTag]);
            break;
          case 'QUALIFICATION':
            references.push(['qualType', strategy.qualType]);
            break;
          case 'ORG_DUTY':
            references.push(['dutyCode', strategy.dutyCode]);
            if (strategy.orgTag != null) references.push(['orgTag', strategy.orgTag]);
            break;
          default:
            break;
        }
        for (const [catalog, code] of references) {
          if (typeof code === 'string' && !catalogCodes.get(catalog)?.has(code)) {
            errors.push(err(flow.file, 0, `${nodeLabel} 策略引用的${labels.get(catalog)} ${code} 不存在`));
          }
        }
      }
    }
  }
  return errors;
}

function matchesRuleOutputType(type, value) {
  if (value == null) return false;
  switch (type) {
    case 'STRING':
    case 'DICT':
    case 'ORG':
    case 'PERSON':
    case 'ROLE':
    case 'FLOW_CODE':
    case 'TEXT':
      return typeof value === 'string';
    case 'NUMBER':
    case 'MONEY':
      return typeof value === 'number' && Number.isFinite(value);
    case 'INTEGER':
    case 'DURATION_MIN':
      return typeof value === 'number' && Number.isInteger(value);
    case 'BOOLEAN':
      return typeof value === 'boolean';
    case 'APPROVER_SPEC':
    case 'JSON':
      return false;
    default:
      return false;
  }
}

function checkNumberRules(seed, ctx) {
  const rules = new Set(
    items(seed, 'config')
      .filter((item) => item.rel === 'config/number-rules.json')
      .map((item) => item.code),
  );
  const errors = [];
  for (const file of ctx.files().filter(
    (entry) => entry.startsWith('server/src/main/java/com/plant/eam/') && entry.endsWith('.java'),
  )) {
    const source = ctx.read(file);
    for (const call of javaCalls(source, 'ModuleDocTypeDef')) {
      const docType = javaString(call.args[0]);
      const ruleCode = javaString(call.args[7]);
      if (docType && ruleCode && !rules.has(ruleCode)) {
        errors.push(err(
          file,
          lineOf(source, call.index),
          `单据类型 ${docType} 引用的编码规则 ${ruleCode} 不在默认配置 config/number-rules.json 中`,
        ));
      }
    }
  }
  return errors;
}

function addDictionaryType(references, argument, file, source, index, kind) {
  const typeCode = javaString(argument);
  if (typeCode) references.push({ typeCode, file, line: lineOf(source, index), kind });
}

function checkSeedDictionaryItem(errors, item, typeCode, itemCode, kind, dictionaryItems, declaredBuiltinItems = new Map()) {
  if (!dictionaryItems.get(typeCode)?.has(itemCode) && !declaredBuiltinItems.get(typeCode)?.has(itemCode)) {
    errors.push(err(item.file, 0, `${kind} 引用的字典项 ${typeCode}/${itemCode} 不在默认配置包中`));
  }
}

function conditionValues(condition, factKey) {
  const values = [];
  const visit = (node) => {
    if (!node || typeof node !== 'object') return;
    if (node.fact === factKey && Object.hasOwn(node, 'value')) values.push(...stringValues(node.value));
    for (const child of Object.values(node)) {
      if (Array.isArray(child)) child.forEach(visit);
      else if (child && typeof child === 'object') visit(child);
    }
  };
  visit(condition);
  return values;
}

function stringValues(value) {
  if (typeof value === 'string') return [value];
  return Array.isArray(value) ? value.filter((entry) => typeof entry === 'string') : [];
}

function dictionaryItemCalls(source) {
  const code = mask(source);
  const pattern = /\b(?:dictionary|dict)[\w$]*\s*\.\s*item\s*\(/gi;
  const calls = [];
  let match;
  while ((match = pattern.exec(code)) != null) {
    const open = match.index + match[0].lastIndexOf('(');
    const close = closingParen(code, open);
    if (close === -1) continue;
    calls.push({
      args: splitJavaArguments(source.slice(open + 1, close)),
      index: match.index,
    });
    pattern.lastIndex = close + 1;
  }
  return calls;
}

function javaCalls(source, className, constructor = true) {
  const calls = [];
  const code = mask(source);
  const pattern = new RegExp(`${constructor ? '\\bnew\\s+(?:[\\w$.]+\\.)?' : '\\b'}${className}\\s*\\(`, 'g');
  let match;
  while ((match = pattern.exec(code)) != null) {
    const open = match.index + match[0].lastIndexOf('(');
    const close = closingParen(code, open);
    if (close === -1) continue;
    calls.push({
      args: splitJavaArguments(code.slice(open + 1, close)),
      index: match.index,
    });
    pattern.lastIndex = close + 1;
  }
  return calls;
}

function closingParen(source, open) {
  let depth = 0;
  let quote = null;
  let escaped = false;
  for (let index = open; index < source.length; index++) {
    const character = source[index];
    if (quote) {
      if (escaped) escaped = false;
      else if (character === '\\') escaped = true;
      else if (character === quote) quote = null;
      continue;
    }
    if (character === '"' || character === "'") quote = character;
    else if (character === '(') depth++;
    else if (character === ')' && --depth === 0) return index;
  }
  return -1;
}

function splitJavaArguments(source) {
  const args = [];
  let start = 0;
  let parentheses = 0;
  let brackets = 0;
  let braces = 0;
  let quote = null;
  let escaped = false;
  for (let index = 0; index < source.length; index++) {
    const character = source[index];
    if (quote) {
      if (escaped) escaped = false;
      else if (character === '\\') escaped = true;
      else if (character === quote) quote = null;
      continue;
    }
    if (character === '"' || character === "'") quote = character;
    else if (character === '(') parentheses++;
    else if (character === ')') parentheses--;
    else if (character === '[') brackets++;
    else if (character === ']') brackets--;
    else if (character === '{') braces++;
    else if (character === '}') braces--;
    else if (character === ',' && parentheses === 0 && brackets === 0 && braces === 0) {
      args.push(source.slice(start, index).trim());
      start = index + 1;
    }
  }
  const last = source.slice(start).trim();
  if (last) args.push(last);
  return args;
}

function javaString(argument) {
  const value = argument?.trim();
  if (!value?.startsWith('"') || !value.endsWith('"')) return null;
  try {
    return JSON.parse(value);
  } catch {
    return null;
  }
}

function javaEnum(argument, enumName) {
  const match = argument?.trim().match(new RegExp(`(?:${enumName}\\.)?([A-Z][A-Z0-9_]*)$`));
  return match?.[1] ?? null;
}

function javaBoolean(argument) {
  return argument?.trim() === 'true';
}

if (isMain(import.meta.url)) await cli({ name, run });

// Q-415：仅一次性引导对象使用专用结构；不开放其他配置对象或业务权限。
function checkBootstrapSeed(ctx, seed, errors) {
  if (!seed.bootstrap) return;
  const { file, data } = seed.bootstrap;
  const schemaFile = `${SCHEMA_DIR}/initial-administrator.schema.json`;
  if (!ctx.exists(schemaFile)) {
    errors.push(err(file, 0, `引导种子缺少专用 JSON Schema（${schemaFile}）`));
    return;
  }
  for (const message of validate(JSON.parse(ctx.read(schemaFile)), data)) errors.push(err(file, 0, message));
  const declared = new Set();
  for (const module of ['iam', 'authz', 'config', 'ops']) {
    const descriptor = `${'server/src/main/java/com/plant/eam'}/${module}/${module[0].toUpperCase()}${module.slice(1)}ModuleDescriptor.java`;
    if (!ctx.exists(descriptor)) continue;
    const source = ctx.read(descriptor);
    for (const call of javaCalls(source, 'ModulePermissionDef')) {
      if (javaString(call.args[1]) === module && javaString(call.args[0])) declared.add(javaString(call.args[0]));
    }
    // 当前 config/ops 描述符通过固定 permission(code,name) 工厂声明权限。
    if (javaCalls(source, 'ModulePermissionDef').some(call => call.args[0]?.trim() === 'code' && javaString(call.args[1]) === module)) {
      for (const call of javaCalls(source, 'permission', false)) {
        if (javaString(call.args[0])) declared.add(javaString(call.args[0]));
      }
    }
  }
  const seen = new Set();
  for (const code of Array.isArray(data?.permissions) ? data.permissions : []) {
    if (seen.has(code)) errors.push(err(file, 0, `引导权限 ${code} 重复`));
    seen.add(code);
    if (!declared.has(code)) errors.push(err(file, 0, `引导权限 ${code} 未由允许的实际模块声明`));
  }
}