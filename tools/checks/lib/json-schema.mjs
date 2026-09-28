// JSON Schema 的一个子集校验器（不依赖第三方包）。
// 支持：type、required、properties、additionalProperties（布尔）、items、enum、const、pattern、
// minLength、maxLength、minimum、maximum、minItems、$ref（仅本文档内 #/$defs/…）。
// 默认配置包的 Schema 只允许使用以上关键字；遇到不支持的关键字报错，避免“以为校验了其实没有”。

const SUPPORTED = new Set([
  '$schema', '$id', '$defs', '$ref', 'title', 'description', 'type', 'required', 'properties',
  'additionalProperties', 'items', 'enum', 'const', 'pattern', 'minLength', 'maxLength', 'minimum',
  'maximum', 'minItems', 'anyOf', 'default', 'examples',
]);

function typeOf(v) {
  if (v === null) return 'null';
  if (Array.isArray(v)) return 'array';
  if (Number.isInteger(v)) return 'integer';
  return typeof v;
}

function typeMatches(v, t) {
  const actual = typeOf(v);
  return t === actual || (t === 'number' && actual === 'integer');
}

export function validate(schema, value, root = schema, at = '$') {
  const errors = [];
  for (const key of Object.keys(schema)) {
    if (!SUPPORTED.has(key)) errors.push(`${at}: Schema 使用了不支持的关键字 ${key}`);
  }
  if (schema.$ref) {
    const m = schema.$ref.match(/^#\/\$defs\/(.+)$/);
    const target = m && root.$defs?.[m[1]];
    if (!target) return [...errors, `${at}: 无法解析 $ref ${schema.$ref}`];
    return [...errors, ...validate(target, value, root, at)];
  }
  if (schema.anyOf && !schema.anyOf.some((variant) => validate(variant, value, root, at).length === 0)) {
    errors.push(`${at}: 不符合 anyOf 声明的任何格式`);
  }
  if (schema.type) {
    const types = Array.isArray(schema.type) ? schema.type : [schema.type];
    if (!types.some((t) => typeMatches(value, t))) return [...errors, `${at}: 类型应为 ${types.join('|')}，实际为 ${typeOf(value)}`];
  }
  if ('const' in schema && JSON.stringify(value) !== JSON.stringify(schema.const)) errors.push(`${at}: 应为 ${JSON.stringify(schema.const)}`);
  if (schema.enum && !schema.enum.some((e) => JSON.stringify(e) === JSON.stringify(value))) {
    errors.push(`${at}: 取值应为 ${schema.enum.map((e) => JSON.stringify(e)).join('、')} 之一`);
  }
  if (typeof value === 'string') {
    if (schema.pattern && !new RegExp(schema.pattern, 'u').test(value)) errors.push(`${at}: 不符合格式 ${schema.pattern}`);
    if (schema.minLength != null && [...value].length < schema.minLength) errors.push(`${at}: 长度不能小于 ${schema.minLength}`);
    if (schema.maxLength != null && [...value].length > schema.maxLength) errors.push(`${at}: 长度不能大于 ${schema.maxLength}`);
  }
  if (typeof value === 'number') {
    if (schema.minimum != null && value < schema.minimum) errors.push(`${at}: 不能小于 ${schema.minimum}`);
    if (schema.maximum != null && value > schema.maximum) errors.push(`${at}: 不能大于 ${schema.maximum}`);
  }
  if (Array.isArray(value)) {
    if (schema.minItems != null && value.length < schema.minItems) errors.push(`${at}: 至少 ${schema.minItems} 项`);
    if (schema.items) value.forEach((v, i) => errors.push(...validate(schema.items, v, root, `${at}[${i}]`)));
  }
  if (typeOf(value) === 'object') {
    for (const r of schema.required ?? []) if (!(r in value)) errors.push(`${at}: 缺少 ${r}`);
    const props = schema.properties ?? {};
    for (const [k, v] of Object.entries(value)) {
      if (props[k]) errors.push(...validate(props[k], v, root, `${at}.${k}`));
      else if (schema.additionalProperties === false) errors.push(`${at}: 不允许的字段 ${k}`);
    }
  }
  return errors;
}
