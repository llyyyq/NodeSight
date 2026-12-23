// 用临时仓库复现交接，不依赖项目当前有几条待办。
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { copyFileSync, mkdirSync, mkdtempSync, realpathSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import test from 'node:test';

test('交接时保留未验项，检查入口与验证记录', async t => {
  const parent = realpathSync(tmpdir());
  const cwd = mkdtempSync(join(parent, 'nodesight-docs-'));
  t.after(() => {
    assert.equal(dirname(realpathSync(cwd)), parent);
    rmSync(cwd, { recursive: true });
  });

  // 即使从 Git 钩子运行，也不能继承调用仓库的索引、工作区或钩子配置。
  const env = Object.fromEntries(Object.entries(process.env).filter(([key]) => !/^GIT_/i.test(key)));
  env.GIT_CONFIG_NOSYSTEM = '1';
  env.GIT_CONFIG_GLOBAL = join(cwd, 'empty-config');
  const git = (...args) => execFileSync('git', args, { cwd, env });
  const put = (path, data) => writeFileSync(join(cwd, path), data + '\n');
  git('init', '--quiet', '--template=');
  for (const path of ['tools', 'docs', 'knowledge']) mkdirSync(join(cwd, path));
  copyFileSync(new URL('./check-docs.mjs', import.meta.url), join(cwd, 'tools/check-docs.mjs'));
  put('README.md', '[入口](AGENTS.md)');
  const guide = '[索引](knowledge/README.md) [进度](MEMORY.md)';
  put('AGENTS.md', guide);
  put('knowledge/README.md', '[进度](../MEMORY.md) [D01](../docs/requirements.md#验收)');
  put('docs/requirements.md', '## 验收\n| D01 |');
  const base = '## 当前进度\n## 未完成事项\n- [ ] **实现**\n- [ ] **复现**\n## 延期事项\n## 长期约定'
    + '\n~~~md\n- [ ] **格式示例**\n~~~';
  const partial = base.replace('- [ ] **实现**', '- [x] **实现** 验证 `示例命令` 通过');
  put('MEMORY.md', base);
  git('add', '.');
  git('-c', 'user.name=Fixture', '-c', 'user.email=test@example.invalid', 'commit', '-qm', 'fixture');

  const cases = [
    ['忽略围栏内的示例', base, 0, /2 pending 实现、复现/],
    ['部分完成', partial, 0, /1 pending 复现/],
    ['复测阻塞重新打开', base.replace('**实现**', '**实现** `示例命令` 缺少样例，补齐后重跑'), 0, /2 pending 实现、复现/],
    ['勾选缺证据', base.replace('[ ]', '[x]'), 1, /missing verification/],
    ['验证命令为空白', partial.replace('示例命令', '  '), 1, /missing verification/],
    ['同名待办', base.replace('复现', '实现'), 1, /duplicate item/],
    ['未验项消失时提醒', partial.replace('- [ ] **复现**', ''), 0, /removed pending item/],
    ['整节遗漏', base.replace('## 延期事项', ''), 1, /missing section/],
    ['入口丢失', base, 1, /missing AI entry link to MEMORY.md/, '[索引](knowledge/README.md)'],
  ];
  for (const [name, body, code, pattern, links = guide] of cases) {
    await t.test(name, () => {
      put('AGENTS.md', links);
      put('MEMORY.md', body);
      const run = spawnSync(process.execPath, ['tools/check-docs.mjs'], { cwd, env, encoding: 'utf8' });
      assert.equal(run.status, code, run.stderr);
      assert.doesNotMatch(run.stderr, /removed pending item.*格式示例/);
      assert.match(run.stdout + run.stderr, pattern);
    });
  }
});
