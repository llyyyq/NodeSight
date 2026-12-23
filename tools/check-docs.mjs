// 以 Git 索引中的路径拼写为准，避免 Windows 上忽略大小写导致坏链漏检。
import { execFileSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import { posix } from 'node:path';
import { fileURLToPath } from 'node:url';

process.chdir(fileURLToPath(new URL('../', import.meta.url)));
const prd = 'docs/requirements.md';
const taskIndex = 'knowledge/README.md';
const agentGuide = 'AGENTS.md';
const entryLinks = new Map([['README.md', agentGuide], [agentGuide, taskIndex]]);
const pending = execFileSync('git', ['ls-files', '--others', '--exclude-standard', '--', '*.md'],
  { encoding: 'utf8' }).trim();
if (pending) console.warn('Untracked Markdown not checked. Stage intended documents and rerun:\n' + pending);
const index = execFileSync('git', ['ls-files', '-z'], { encoding: 'utf8' });
const files = new Set(index.split('\0').filter(path => path && existsSync(path)));
const targets = new Set(files);
for (const file of files) {
  for (let dir = posix.dirname(file); dir !== '.'; dir = posix.dirname(dir)) {
    targets.add(dir);
  }
}

const docs = new Map();
const cases = new Map();
const covered = new Set();
const errors = [];
let count = 0;

// 仅覆盖本仓库的普通井号标题和行内相对链接，忽略围栏代码。
for (const file of files) {
  if (!file.endsWith('.md')) continue;
  const headings = new Set();
  const lines = readFileSync(file, 'utf8').split(/\r?\n/);
  let fence = '';
  let section;
  lines.forEach((line, i) => {
    const marker = line.match(/^\s*(```|~~~)/)?.[1];
    if (marker && (!fence || marker === fence)) {
      fence = fence ? '' : marker;
      lines[i] = '';
    }
    if (fence) {
      lines[i] = '';
      return;
    }
    const title = line.match(/^#{1,6}\s+(.+)$/)?.[1];
    if (title) {
      const base = title.trim().toLowerCase().replace(/[^\p{L}\p{N}_ -]/gu, '').replaceAll(' ', '-');
      let slug = base;
      for (let n = 1; headings.has(slug); n++) slug = base + '-' + n;
      section = slug;
      headings.add(slug);
    }
    if (file === prd) {
      const id = line.match(/^\|\s*([A-Z]\d{2}[a-z]?)\s*\|/)?.[1];
      if (id) {
        if (cases.has(id)) errors.push(file + ':' + (i + 1) + ' duplicate case ' + id);
        cases.set(id, section);
      }
    }
  });
  docs.set(file, { headings, lines });
}

for (const file of [prd, taskIndex, agentGuide, 'README.md']) {
  if (!docs.has(file)) errors.push('Missing tracked document: ' + file);
}
for (const [file, { lines }] of docs) {
  lines.forEach((line, i) => {
    const fail = message => errors.push(file + ':' + (i + 1) + ' ' + message);
    const prose = line.replace(/`[^`]*`/g, '');
    for (const [, label, href] of prose.matchAll(/\[([^\]]*)\]\(([^)\s]*)\)/g)) {
      if (/^(https?:|mailto:)/i.test(href)) continue;
      count++;
      let path, anchor;
      try {
        [path, anchor] = href.split('#').map(decodeURIComponent);
      } catch {
        fail('Invalid URL encoding: ' + href);
        continue;
      }
      const target = path ? posix.join(posix.dirname(file), path).replace(/\/$/, '') : file;
      if (!href || path.startsWith('/') || !targets.has(target)) fail('Missing path or wrong case: ' + href);
      if (anchor && !docs.get(target)?.headings.has(anchor)) fail('Unknown heading: ' + href);
      // 入口要能读到文件开头的实现状态。只指向验证小节的链接不能替代它。
      if (!anchor && entryLinks.get(file) === target) entryLinks.delete(file);
      if (file !== taskIndex || target !== prd) continue;
      for (const id of label.match(/[A-Z]\d{2}[a-z]?/g) ?? []) {
        if (!cases.has(id) || cases.get(id) !== anchor) fail('Unknown or misplaced case: ' + id);
        covered.add(id);
      }
    }
  });
}

for (const [from, to] of entryLinks) errors.push(from + ' missing AI entry link to ' + to);
if (!cases.size) errors.push('No PRD acceptance cases found');
for (const id of cases.keys()) {
  if (!covered.has(id)) errors.push(taskIndex + ' missing case: ' + id);
}
if (errors.length) {
  console.error(errors.join('\n'));
  process.exitCode = 1;
} else {
  console.log('OK: %d Markdown files, %d local links, %d acceptance cases', docs.size, count, cases.size);
}
