'use strict';

// Issue 被已合并的 PR 关闭后，从待分诊换成已合并
// 监听 Issue 关闭而不是 PR 合并：合并后 GitHub 会自动关闭关联的 Issue，叠在其他分支上的 PR 也能覆盖到
// Refs 等普通引用不会出现在关闭关系里，可能只完成了一部分，不处理
const MERGED_LABEL = 'status: merged';
const TRIAGE_LABEL = 'status: needs-triage';

const CLOSED_ISSUE_QUERY = `
  query($owner: String!, $repo: String!, $number: Int!) {
    repository(owner: $owner, name: $repo) {
      issue(number: $number) {
        labels(first: 100) { nodes { name } }
        closedByPullRequestsReferences(first: 100) {
          nodes { number state repository { name owner { login } } }
        }
      }
    }
  }`;

async function applyMergedLabel({ github, context, core }) {
  const { action, issue } = context.payload;
  if (action !== 'closed' || !issue) return false;
  const { owner, repo } = context.repo;
  const { repository } = await github.graphql(CLOSED_ISSUE_QUERY, { owner, repo, number: issue.number });
  const { labels, closedByPullRequestsReferences: references } = repository.issue;
  const home = `${owner}/${repo}`.toLowerCase();
  // fork 自己仓库里的 PR 也能声明关闭这里的 Issue，合并到那边不算
  const merged = references.nodes.filter(pr => pr.state === 'MERGED' &&
    `${pr.repository.owner.login}/${pr.repository.name}`.toLowerCase() === home);
  if (!merged.length) {
    core.info(`Issue #${issue.number}: not closed by a merged pull request`);
    return false;
  }
  const target = { owner, repo, issue_number: issue.number };
  const current = new Set(labels.nodes.map(label => label.name.toLowerCase()));
  // 先加后删，中途失败时不会丢掉状态标签，重跑即可补齐
  if (!current.has(MERGED_LABEL)) await github.rest.issues.addLabels({ ...target, labels: [MERGED_LABEL] });
  if (current.has(TRIAGE_LABEL)) await github.rest.issues.removeLabel({ ...target, name: TRIAGE_LABEL });
  core.info(`Issue #${issue.number}: merged in ${merged.map(pr => `#${pr.number}`).join(', ')}`);
  return true;
}

module.exports = { MERGED_LABEL, TRIAGE_LABEL, applyMergedLabel };
