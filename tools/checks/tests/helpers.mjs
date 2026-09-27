// 自测辅助：在临时目录中按给定文件建立一个小仓库，返回检查上下文。
import fs from 'node:fs';
import os from 'node:os';
import path from 'node:path';
import { createContext } from '../lib/repo.mjs';

export const BASE_CONFIG = {
  layout: { bigFileWhitelist: ['**/*.woff2'] },
  sqlConcat: { whitelist: [] },
  acCoverage: { enforcedPrefixes: [] },
};

export function makeRepo(files, config = BASE_CONFIG) {
  const root = fs.mkdtempSync(path.join(os.tmpdir(), 'eam-checks-'));
  for (const [rel, content] of Object.entries(files)) {
    const abs = path.join(root, rel);
    fs.mkdirSync(path.dirname(abs), { recursive: true });
    fs.writeFileSync(abs, content);
  }
  return createContext(root, { useGit: false, config });
}

export function messages(r) {
  return r.errors.map((e) => `${e.file}:${e.line} ${e.message}`);
}

export const JAVA_MAIN = 'server/src/main/java/com/plant/eam';
