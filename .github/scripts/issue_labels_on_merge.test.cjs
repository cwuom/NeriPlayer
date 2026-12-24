'use strict';

const assert = require('node:assert/strict');
const test = require('node:test');
const definitions = require('../labels.json');
const { MERGED_LABEL, TRIAGE_LABEL, applyMergedLabel } = require('./issue_labels_on_merge.cjs');

const repo = { owner: 'Owner', repo: 'Repo' };
const target = { ...repo, issue_number: 12 };
const pullRequest = (number, state = 'MERGED', owner = 'Owner', name = 'Repo') =>
  ({ number, state, repository: { name, owner: { login: owner } } });

async function run({ references = [], labels = [], payload = { action: 'closed', issue: { number: 12 } } }) {
  const calls = [];
  const logs = [];
  const result = await applyMergedLabel({
    context: { repo, payload },
    core: { info(message) { logs.push(message); } },
    github: {
      graphql: async (query, variables) => {
        calls.push(['query', variables]);
        return { repository: { issue: {
          labels: { nodes: labels.map(name => ({ name })) },
          closedByPullRequestsReferences: { nodes: references },
        } } };
      },
      rest: { issues: {
        addLabels: async args => { calls.push(['add', args]); },
        removeLabel: async args => { calls.push(['remove', args]); },
      } },
    },
  });
  return { result, calls, logs, writes: calls.filter(([kind]) => kind !== 'query') };
}

const add = ['add', { ...target, labels: [MERGED_LABEL] }];
const remove = ['remove', { ...target, name: TRIAGE_LABEL }];

test('被已合并的 PR 关闭时加上已合并并移除待分诊', async () => {
  const { result, calls, logs } = await run({ references: [pullRequest(7)], labels: ['bug', TRIAGE_LABEL] });
  assert.equal(result, true);
  assert.deepEqual(calls, [['query', { ...repo, number: 12 }], add, remove]);
  assert.deepEqual(logs, ['Issue #12: merged in #7']);
});

test('没有待分诊标签时只加已合并，其余标签不动', async () => {
  const { writes } = await run({ references: [pullRequest(7)], labels: ['enhancement', 'P1', 'status: confirmed'] });
  assert.deepEqual(writes, [add]);
});

test('手动关闭、PR 未合并或合并在其他仓库时保留原标签', async () => {
  for (const references of [
    [],
    [pullRequest(7, 'OPEN')],
    [pullRequest(7, 'CLOSED')],
    [pullRequest(7, 'MERGED', 'Fork')],
    [pullRequest(7, 'MERGED', 'Owner', 'Other')],
  ]) {
    const { result, writes, logs } = await run({ references, labels: [TRIAGE_LABEL] });
    assert.equal(result, false);
    assert.deepEqual(writes, []);
    assert.deepEqual(logs, ['Issue #12: not closed by a merged pull request']);
  }
});

test('多个关联 PR 中有一个已合并即可，仓库名大小写不影响匹配', async () => {
  const { writes, logs } = await run({
    references: [pullRequest(7, 'OPEN'), pullRequest(8, 'MERGED', 'owner', 'repo')], labels: [TRIAGE_LABEL],
  });
  assert.deepEqual(writes, [add, remove]);
  assert.deepEqual(logs, ['Issue #12: merged in #8']);
});

test('重跑时标签已就位则不再写入', async () => {
  const { result, writes } = await run({ references: [pullRequest(7)], labels: ['bug', MERGED_LABEL] });
  assert.equal(result, true);
  assert.deepEqual(writes, []);
});

test('其他 Issue 事件不调用 API', async () => {
  for (const action of ['opened', 'reopened']) {
    const { result, calls } = await run({ references: [pullRequest(7)], payload: { action, issue: { number: 12 } } });
    assert.equal(result, false);
    assert.deepEqual(calls, []);
  }
});

test('用到的状态标签都在清单中', () => {
  const names = new Set(definitions.map(label => label.name));
  for (const name of [MERGED_LABEL, TRIAGE_LABEL]) assert.ok(names.has(name), name);
});
