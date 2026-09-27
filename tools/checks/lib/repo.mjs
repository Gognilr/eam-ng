// 检查脚本的公共部分：文件清单、读取、源码遮蔽、报告与命令行入口。
// 只使用 Node.js 内置模块（WP-0.2 要求不依赖第三方包）。
import { execFileSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

export const REPO_ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..', '..', '..');

const WALK_SKIP = new Set(['.git', 'node_modules', 'target', 'dist', 'build', '.gradle', '.tools']);

/** 检查上下文：root 为仓库根目录；文件路径一律为相对根目录、以 / 分隔。 */
export function createContext(root = REPO_ROOT, options = {}) {
  const useGit = options.useGit ?? fs.existsSync(path.join(root, '.git'));
  let cache = null;
  const ctx = {
    root,
    files() {
      if (!cache) cache = useGit ? gitFiles(root) : walkFiles(root);
      return cache;
    },
    exists(rel) {
      return fs.existsSync(path.join(root, rel));
    },
    read(rel) {
      return fs.readFileSync(path.join(root, rel), 'utf8');
    },
    size(rel) {
      return fs.statSync(path.join(root, rel)).size;
    },
    write(rel, content) {
      fs.mkdirSync(path.dirname(path.join(root, rel)), { recursive: true });
      fs.writeFileSync(path.join(root, rel), content, 'utf8');
    },
    config: loadConfig(root, options.config),
  };
  return ctx;
}

function gitFiles(root) {
  const out = execFileSync('git', ['-c', 'core.quotepath=false', 'ls-files', '-co', '--exclude-standard', '-z'], {
    cwd: root,
    encoding: 'utf8',
    maxBuffer: 64 * 1024 * 1024,
  });
  return out
    .split('\0')
    .filter(Boolean)
    .filter((f) => fs.existsSync(path.join(root, f)))
    .sort();
}

function walkFiles(root) {
  const result = [];
  const walk = (dir, rel) => {
    for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
      if (entry.isDirectory() && WALK_SKIP.has(entry.name)) continue;
      const childRel = rel ? `${rel}/${entry.name}` : entry.name;
      if (entry.isDirectory()) walk(path.join(dir, entry.name), childRel);
      else result.push(childRel);
    }
  };
  walk(root, '');
  return result.sort();
}

function loadConfig(root, override) {
  if (override) return override;
  const file = path.join(root, 'tools', 'checks', 'config.json');
  return fs.existsSync(file) ? JSON.parse(fs.readFileSync(file, 'utf8')) : {};
}

/** 简单的通配符：** 匹配任意层目录，* 匹配一段中的任意字符。 */
export function globToRegExp(glob) {
  let re = '';
  for (let i = 0; i < glob.length; i++) {
    const c = glob[i];
    if (c === '*' && glob[i + 1] === '*') {
      re += '.*';
      i++;
      if (glob[i + 1] === '/') i++;
    } else if (c === '*') re += '[^/]*';
    else if (c === '?') re += '[^/]';
    else re += c.replace(/[.+^${}()|[\]\\]/g, '\\$&');
  }
  return new RegExp(`^${re}$`);
}

export function matchesAny(file, globs = []) {
  return globs.some((g) => globToRegExp(g).test(file));
}

/**
 * 遮蔽源码中的注释和（可选）字符串，保留换行和列位置。
 * 适用于 Java、Kotlin、TypeScript（模板字符串按普通字符串处理，不解析 ${} 嵌套）。
 */
export function mask(src, { comments = true, strings = false } = {}) {
  const out = src.split('');
  const blank = (from, to) => {
    for (let k = from; k < to; k++) if (out[k] !== '\n' && out[k] !== '\r') out[k] = ' ';
  };
  let i = 0;
  while (i < src.length) {
    const c = src[i];
    const n = src[i + 1];
    if (c === '/' && n === '/') {
      const end = src.indexOf('\n', i);
      const stop = end === -1 ? src.length : end;
      if (comments) blank(i, stop);
      i = stop;
    } else if (c === '/' && n === '*') {
      const end = src.indexOf('*/', i + 2);
      const stop = end === -1 ? src.length : end + 2;
      if (comments) blank(i, stop);
      i = stop;
    } else if (c === '"' && src.startsWith('"""', i)) {
      const end = src.indexOf('"""', i + 3);
      const stop = end === -1 ? src.length : end + 3;
      if (strings) blank(i + 3, stop - 3);
      i = stop;
    } else if (c === '"' || c === "'" || c === '`') {
      let j = i + 1;
      while (j < src.length && src[j] !== c && !(src[j] === '\n' && c !== '`')) {
        if (src[j] === '\\') j++;
        j++;
      }
      if (strings) blank(i + 1, j);
      i = j + 1;
    } else i++;
  }
  return out.join('');
}

export function lineOf(text, index) {
  let line = 1;
  for (let k = 0; k < index && k < text.length; k++) if (text[k] === '\n') line++;
  return line;
}

/** 某一行或上一行带有豁免标记（例如 // hardcode-ok: 分页大小）。 */
export function hasMarker(lines, lineNo, marker) {
  const re = new RegExp(`${marker}\\s*[:：]\\s*\\S`);
  return re.test(lines[lineNo - 1] ?? '') || re.test(lines[lineNo - 2] ?? '');
}

/** 模块编码：com/plant/eam/<模块>/ 下的第一级包。 */
export function moduleOf(file) {
  const m = file.match(/\/com\/plant\/eam\/([a-z0-9]+)\//);
  return m ? m[1] : null;
}

export function result(errors = [], notes = []) {
  return { errors, notes };
}

export function err(file, line, message) {
  return { file, line, message };
}

export function formatIssue(e) {
  const where = e.file ? `${e.file}${e.line ? `:${e.line}` : ''}` : '';
  return where ? `${where}  ${e.message}` : e.message;
}

/** 单个检查的命令行入口：node tools/checks/<名称>.mjs */
export async function cli(check, argv = process.argv.slice(2)) {
  const ctx = createContext(REPO_ROOT);
  const r = await check.run(ctx, { argv });
  for (const n of r.notes) console.log(`  · ${n}`);
  for (const e of r.errors) console.log(`  ✗ ${formatIssue(e)}`);
  console.log(r.errors.length ? `${check.name}：失败（${r.errors.length} 项）` : `${check.name}：通过`);
  process.exitCode = r.errors.length ? 1 : 0;
}

export function isMain(metaUrl) {
  return process.argv[1] && pathToFileURL(path.resolve(process.argv[1])).href === metaUrl;
}
