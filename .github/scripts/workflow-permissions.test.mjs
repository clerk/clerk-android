import assert from 'node:assert/strict';
import path from 'node:path';
import { describe, it } from 'node:test';
import { fileURLToPath } from 'node:url';

import {
  checksOutPullRequestCode,
  hasTopLevelPermissions,
  readWorkflows,
  writeGrants,
} from './workflow-permissions.mjs';

const WORKFLOWS = path.join(path.dirname(fileURLToPath(import.meta.url)), '../workflows');

const ALLOWED_WRITE_GRANTS = [
  'code-owner-approval.yml rerun-failed/actions',
  'rake-dependencies.yml rake/contents',
  'rake-dependencies.yml rake/pull-requests',
  'renovate-approval.yml workflow/pull-requests',
  'team-review-request.yml team-review-request/app:pull-requests',
  'team-review-request.yml team-review-request/pull-requests',
];

const WORKFLOWS_STILL_ON_THE_DEFAULT_TOKEN = [
  'docs.yml',
  'firebase-app-distribution.yml',
  'manual-release.yml',
];

describe('writeGrants', () => {
  it('finds workflow and job write grants', () => {
    const text = [
      'permissions:',
      '  contents: read',
      '  pull-requests: write',
      'jobs:',
      '  build:',
      '    permissions:',
      '      actions: write # needed to re-run',
      '    steps:',
      '      - uses: actions/create-github-app-token@v2',
      '        with:',
      '          permission-contents: write',
      '  other:',
      '    permissions: write-all',
    ].join('\n');

    assert.deepEqual(writeGrants(text), [
      { job: 'workflow', permission: 'pull-requests' },
      { job: 'build', permission: 'actions' },
      { job: 'build', permission: 'app:contents' },
      { job: 'other', permission: 'write-all' },
    ]);
  });

  it('ignores read grants and comments', () => {
    assert.deepEqual(writeGrants('permissions:\n  contents: read\n  # issues: write\n'), []);
  });

  it('reads inline permission maps at workflow and job scope', () => {
    const text = [
      'permissions: {contents: write, issues: read}',
      'jobs:',
      '  build:',
      '    permissions: { pull-requests: write }',
      '  lint:',
      '    permissions: {}',
      '  test:',
      '    permissions: {contents: read}',
    ].join('\n');
    assert.deepEqual(writeGrants(text), [
      { job: 'workflow', permission: 'contents' },
      { job: 'build', permission: 'pull-requests' },
    ]);
  });
});

describe('checksOutPullRequestCode', () => {
  it('flags pull_request_target workflows that use the pull request head', () => {
    const text = 'on:\n  pull_request_target:\njobs:\n  a:\n    steps:\n      - with:\n          ref: ${{ github.event.pull_request.head.sha }}\n';
    assert.equal(checksOutPullRequestCode(text), true);
  });

  it('allows pull_request workflows that use the head', () => {
    const text = 'on:\n  pull_request:\njobs:\n  a:\n    steps:\n      - with:\n          ref: ${{ github.event.pull_request.head.sha }}\n';
    assert.equal(checksOutPullRequestCode(text), false);
  });
});

describe('the workflows in this repository', () => {
  const workflows = readWorkflows(WORKFLOWS);

  it('each set their own permissions', () => {
    const missing = workflows.filter(({ text }) => !hasTopLevelPermissions(text)).map(({ file }) => file);
    assert.deepEqual(
      missing,
      WORKFLOWS_STILL_ON_THE_DEFAULT_TOKEN,
      'Add a top-level permissions block, such as `contents: read`. A workflow without one gets the repository default token, which can write.',
    );
  });

  it('grant write access only where it is allowed', () => {
    const grants = workflows.flatMap(({ file, text }) =>
      writeGrants(text).map(({ job, permission }) => `${file} ${job}/${permission}`),
    );
    assert.deepEqual(
      grants.sort(),
      [...ALLOWED_WRITE_GRANTS].sort(),
      'A new or broader write grant must be added to ALLOWED_WRITE_GRANTS, so review sees it next to the workflow change.',
    );
  });

  it('never run pull request code with pull_request_target', () => {
    const unsafe = workflows.filter(({ text }) => checksOutPullRequestCode(text)).map(({ file }) => file);
    assert.deepEqual(unsafe, [], 'pull_request_target has secrets and a write token, so it must not run pull request code.');
  });
});
