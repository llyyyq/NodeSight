// 以 Git 索引中的路径拼写为准，避免 Windows 上忽略大小写导致坏链漏检。
import { execFileSync, spawnSync } from 'node:child_process';
import { existsSync, readFileSync } from 'node:fs';
import { posix } from 'node:path';
import { fileURLToPath } from 'node:url';

process.chdir(fileURLToPath(new URL('../', import.meta.url)));
const prd = 'docs/requirements.md';
const taskIndex = 'knowledge/README.md';
const agentGuide = 'AGENTS.md';
const memory = 'MEMORY.md';
const entryLinks = new Map([
  ['README.md', new Set([agentGuide])],
  [agentGuide, new Set([taskIndex, memory])],
  [taskIndex, new Set([memory])],
]);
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

// 对工作区和历史版本使用相同规则，跳过围栏代码并保留原行号。
function proseLines(text) {
  let fence = '';
  return text.split(/\r?\n/).map(line => {
    const marker = line.match(/^\s*(```|~~~)/)?.[1];
    if (marker && (!fence || marker === fence)) {
      fence = fence ? '' : marker;
      return '';
    }
    return fence ? '' : line;
  });
}

// 仅覆盖本仓库的普通井号标题和行内相对链接。
for (const file of files) {
  if (!file.endsWith('.md')) continue;
  const headings = new Set();
  const lines = proseLines(readFileSync(file, 'utf8'));
  let section;
  lines.forEach((line, i) => {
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

for (const file of [prd, taskIndex, agentGuide, memory, 'README.md']) {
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
      if (!anchor) entryLinks.get(file)?.delete(target);
      if ((file !== taskIndex && file !== memory) || target !== prd) continue;
      for (const id of label.match(/[A-Z]\d{2}[a-z]?/g) ?? []) {
        if (!cases.has(id) || cases.get(id) !== anchor) fail('Unknown or misplaced case: ' + id);
        if (file === taskIndex) covered.add(id);
      }
    }
  });
}

for (const [from, targets] of entryLinks) {
  for (const to of targets) errors.push(from + ' missing AI entry link to ' + to);
}
if (!cases.size) errors.push('No PRD acceptance cases found');
for (const id of cases.keys()) {
  if (!covered.has(id)) errors.push(taskIndex + ' missing case: ' + id);
}
// 只核对交接记录的格式，绝不执行 Markdown 中的命令。
const openTasks = [];
const current = docs.get(memory);
if (current) {
  for (const section of ['当前进度', '未完成事项', '延期事项', '长期约定']) {
    if (!current.headings.has(section)) errors.push(memory + ' missing section: ' + section);
  }
  const task = /^- \[([ xX])\] \*\*(.+?)\*\*/;
  const titles = new Set();
  current.lines.forEach((line, i) => {
    if (!/^\s*[-*+]\s+\[[ xX]?\]/.test(line)) return;
    const where = memory + ':' + (i + 1);
    const match = line.match(task);
    if (!match || !match[2].trim()) return errors.push(where + ' invalid task, use - [ ] **标题**');
    const title = match[2].trim();
    if (titles.has(title)) errors.push(where + ' duplicate item: ' + title);
    titles.add(title);
    if (match[1] === ' ') {
      openTasks.push(title);
    } else if (!line.match(/验证\s*`([^`]+)`\s*通过/)?.[1].trim()) {
      errors.push(where + ' missing verification: ' + title);
    }
  });

  // 首次加入清单时没有旧版。重命名和取消任务都可能合理，只提醒复核。
  const previous = spawnSync('git', ['show', 'HEAD:' + memory], { encoding: 'utf8' });
  if (previous.status === 0) {
    for (const line of proseLines(previous.stdout)) {
      const match = line.match(task);
      if (match?.[1] === ' ' && !titles.has(match[2].trim())) {
        console.warn(memory + ' removed pending item, review the diff: ' + match[2]);
      }
    }
  }
}
if (errors.length) {
  console.error(errors.join('\n'));
  process.exitCode = 1;
} else {
  console.log('OK: %d Markdown files, %d local links, %d acceptance cases', docs.size, count, cases.size);
  console.log('%s: %d pending %s', memory, openTasks.length, openTasks.join('、'));
}
