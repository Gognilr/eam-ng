// datascope-jdbc：JdbcTemplate 手写 SQL 的数据范围证据检查（02 第 3.10 节；红线 4）。
//
// 背景：项目实际用 JdbcTemplate 手写 SQL（0 个 MyBatis Mapper），datascope-check 只能检查
// Mapper 接口，对 app 层完全无效。本检查补这一块，但**默认只报告、不失败**：
// 静态分析无法区分“入口方法自己校验”和“私有助手由已校验的调用方保证”，直接判错会产生
// 大量误报（实测 45 个访问范围主体表的类中 23 个没有直接证据）。
//
// 规则：
// 1. 从迁移脚本推导“范围主体表”：带 owner_org_id，或同时带 specialty_code 与 domain_code 的表；
// 2. 扫描 server/src/main/java/**/app/*.java 中引用这些表的 SQL 字符串；
// 3. 类内出现范围调用（scopeOf / scopeGrantsJson / includesDocument / requireRead /
//    requireWrite / canRead）或 @NoDataScope(reason) 声明，即视为已处理；
// 4. 默认把这些类列为 note；加 --strict 时改为错误，供后续批次收紧门禁。
import { cli, err, isMain, result } from './lib/repo.mjs';

export const name = 'datascope-jdbc';

const MIGRATION = /^server\/src\/main\/resources\/db\/migration\/.+\.sql$/;
const APP_JAVA = /^server\/src\/main\/java\/.+\/app\/[^/]+\.java$/;
const EVIDENCE =
    /\bscopeOf\s*\(|\bscopeGrantsJson\b|\bincludesDocument\s*\(|\brequireRead\s*\(|\brequireWrite\s*\(|\bcanRead\s*\(/;
// 02 第 3.10 节：没有范围调用时必须用 @NoDataScope(reason) 写明原因；JdbcTemplate 类同样适用
const DECLARED = /@NoDataScope\s*\(/;
const TABLE_REF = /\b(?:from|join|into|update)\s+([a-z_]+\.[a-z_]+)/gi;

/** 从迁移脚本中找出范围主体表。 */
export function scopeTables(files, read) {
    const tables = new Set();
    for (const file of files.filter((f) => MIGRATION.test(f))) {
        const sql = read(file);
        for (const m of sql.matchAll(/create table (?:if not exists )?([a-z_]+\.[a-z_]+)\s*\(([\s\S]*?)\n\);/gi)) {
            const table = m[1].toLowerCase();
            // sys.* 是平台自有表（范围规则、终端、检索索引），由所属模块自己维护，不纳入业务范围检查
            if (table.startsWith('sys.')) continue;
            const body = m[2].toLowerCase();
            if (body.includes('owner_org_id') || (body.includes('specialty_code') && body.includes('domain_code'))) {
                tables.add(table);
            }
        }
    }
    return tables;
}

export function run(ctx, options = {}) {
    const files = ctx.files();
    const tables = scopeTables(files, (f) => ctx.read(f));
    if (!tables.size) return result([], ['未找到迁移脚本，跳过 JdbcTemplate 范围检查']);

    const gaps = [];
    let touched = 0;
    for (const file of files.filter((f) => APP_JAVA.test(f))) {
        const src = ctx.read(file);
        const refs = new Set();
        for (const m of src.matchAll(TABLE_REF)) {
            if (tables.has(m[1].toLowerCase())) refs.add(m[1].toLowerCase());
        }
        if (!refs.size) continue;
        touched++;
        if (!EVIDENCE.test(src) && !DECLARED.test(src)) gaps.push({ file, tables: [...refs].sort().join('、') });
    }

    const notes = [
        `范围主体表 ${tables.size} 个；访问它们的 app 类 ${touched} 个，其中 ${gaps.length} 个既无范围调用也无 @NoDataScope 声明`,
    ];
    if (gaps.length) {
        notes.push('未声明的类（内部助手也可能落在这里，确认无问题后加 @NoDataScope(reason) 或 // datascope-ok: 原因）');
        for (const g of gaps.slice(0, 20)) notes.push(`  ${g.file}（${g.tables}）`);
        if (gaps.length > 20) notes.push(`  …其余 ${gaps.length - 20} 个见 --strict 输出`);
    }
    const strict = (options.argv ?? []).includes('--strict');
    const errors = strict ? gaps.map((g) => err(g.file, 0, `访问范围主体表 ${g.tables}，既无范围调用也无 @NoDataScope 声明`)) : [];
    return result(errors, notes);
}

if (isMain(import.meta.url)) await cli({ name, run });
