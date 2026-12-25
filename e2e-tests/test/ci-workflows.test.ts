import '@clerk/internal-mobile-e2e/testing/git-env';
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readdirSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, matchesGlob } from 'node:path';
import { describe, it } from 'node:test';

const WORKFLOWS = join(import.meta.dirname, '..', '..', '.github', 'workflows');
const read = (file: string): string => readFileSync(join(WORKFLOWS, file), 'utf8');
const files = readdirSync(WORKFLOWS).filter((file) => file.endsWith('.yml')).sort();

interface Context {
  readonly event: string;
  readonly ref?: string;
  readonly repository?: string;
  readonly draft?: boolean;
  readonly cancelled?: boolean;
  readonly needs?: Readonly<Record<string, string>>;
  readonly inputs?: Readonly<Record<string, boolean | string>>;
  readonly matrix?: Readonly<Record<string, string | boolean>>;
  readonly earlierStepFailed?: boolean;
  readonly runnerFiles?: readonly string[];
}

function triggers(workflow: string): string {
  const start = workflow.indexOf('\non:\n');
  return workflow.slice(start, workflow.indexOf('\n\n', start + 1));
}

function jobs(workflow: string): ReadonlyMap<string, string> {
  const section = workflow.slice(workflow.indexOf('\njobs:\n'));
  return new Map(section.split(/\n(?= {2}[\w-]+:\n)/).slice(1).map((text) => [/^ {2}([\w-]+):/.exec(text)![1]!, text]));
}

// GitHub compares values of different types as numbers, so null == false is true there.
function eq(left: unknown, right: unknown): boolean {
  if (typeof left === 'string' && typeof right === 'string') return left.toLowerCase() === right.toLowerCase();
  return left === right || Number(left) === Number(right);
}

function evaluate(condition: string, context: Context): boolean {
  const bare = condition.replace(/^\$\{\{ (.+) \}\}$/, '$1');
  // GitHub adds success() to a condition that calls no status function.
  return Boolean(compute(/\b(?:always|cancelled|failure|success)\(\)/.test(bare) ? bare : `success() && (${bare})`, context));
}

function compute(expression: string, context: Context): unknown {
  const value = (path: string): unknown => {
    if (path === 'github.event_name') return context.event;
    if (path === 'github.repository') return context.repository ?? 'clerk/clerk-android';
    if (path === 'github.ref') return context.ref ?? 'refs/heads/main';
    if (path === 'github.event.pull_request.draft') return context.event === 'pull_request' ? (context.draft ?? false) : null;
    const need = /^needs\.([\w-]+)\.result$/.exec(path);
    if (need) return context.needs?.[need[1]!] ?? '';
    const input = /^inputs\.(\w+)$/.exec(path);
    if (input) return context.inputs?.[input[1]!] ?? null;
    const entry = /^matrix\.([\w-]+)$/.exec(path);
    if (entry) return context.matrix?.[entry[1]!] ?? null;
    // An unset repository variable reads as an empty string.
    if (path.startsWith('vars.')) return '';
    throw new Error(`no value for ${path} in ${expression}`);
  };
  const literal = String.raw`"(?:[^"\\]|\\.)*"|null|true|false`;
  const results = Object.values(context.needs ?? {});
  const script = expression
    .replaceAll(/hashFiles\('([^']*)'\)/g, (_, pattern: string) => JSON.stringify((context.runnerFiles ?? []).some((file) => matchesGlob(file, pattern)) ? 'hash' : ''))
    .replaceAll('success()', String(!(context.cancelled ?? false) && !(context.earlierStepFailed ?? false) && results.every((result) => result === 'success')))
    .replaceAll('failure()', String((context.earlierStepFailed ?? false) || results.includes('failure')))
    .replaceAll('cancelled()', String(context.cancelled ?? false))
    .replaceAll('always()', 'true')
    .replaceAll('needs.*.result', JSON.stringify(results))
    .replaceAll(/'([^']*)'/g, (_, text: string) => JSON.stringify(text))
    .replaceAll(/\b(?:github|needs|inputs|matrix|vars)\.[\w.-]+/g, (path) => JSON.stringify(value(path)))
    .replaceAll(new RegExp(`(${literal}) (==|!=) (${literal})`, 'g'), (_, left: string, op: string, right: string) => `${op === '!=' ? '!' : ''}eq(${left}, ${right})`);
  const contains = (list: readonly unknown[], item: unknown): boolean => list.some((entry) => eq(entry, item));
  return new Function('eq', 'contains', `return ${script};`)(eq, contains);
}

function setting(text: string, context: Context): unknown {
  const expression = /^\$\{\{ (.+) \}\}$/.exec(text)?.[1];
  return expression === undefined ? text : compute(expression, context);
}

function ranJobs(context: Context): readonly string[] {
  const ran: string[] = [];
  for (const file of files) {
    const on = triggers(read(file));
    const triggered = context.event === 'push' ? /^ {2}push:\n {4}branches: \[main\]$/m.test(on) : new RegExp(`^ {2}${context.event}:`, 'm').test(on);
    if (!triggered) continue;
    const started = new Set<string>();
    for (const [name, text] of jobs(read(file))) {
      const condition = /^ {4}if: (.+)$/m.exec(text)?.[1];
      const needs = /^ {4}needs: \[?([^\]\n]+)\]?$/m.exec(text)?.[1]?.split(',').map((need) => need.trim()) ?? [];
      if (condition === undefined ? needs.every((need) => started.has(need)) : evaluate(condition, context)) {
        started.add(name);
        ran.push(`${file} ${name}`);
      }
    }
  }
  return ran;
}

const READ_RUNS_AND_PULLS = ['actions: read', 'contents: read', 'pull-requests: read'];

const permissions = (text: string): string[] => (/^ {4}permissions:\n((?: {6}[\w-]+: \w+\n)+)/m.exec(text)?.[1] ?? '').trim().split('\n').filter(Boolean).map((line) => line.trim());

const PULL_REQUEST_JOBS = [
  'android-test.yml e2e-runner-tests',
  'android-test.yml test-module',
  'android-test.yml api-check',
  'android.yml build-module',
  'checks.yml checks',
  'code-owner-approval.yml code-owner-approval',
  'detekt.yml detekt',
];

describe('a pull request', () => {
  it('runs only the build, unit test, and lint jobs', () => {
    assert.deepEqual(ranJobs({ event: 'pull_request', draft: false }), PULL_REQUEST_JOBS);
  });

  it('runs no job while it is a draft', () => {
    assert.deepEqual(ranJobs({ event: 'pull_request', draft: true }), []);
  });

  it('runs the same jobs in the merge queue, on the commit main will get', () => {
    assert.deepEqual(ranJobs({ event: 'merge_group' }), PULL_REQUEST_JOBS);
  });

  it('runs again on the push to main only in the jobs that save the Gradle cache, the one cache pull requests read', () => {
    assert.deepEqual(ranJobs({ event: 'push' }), ['android-test.yml test-module', 'checks.yml checks', 'detekt.yml detekt']);
  });

  // setup-gradle restores nothing when another step has already created ~/.gradle/caches, as setup-java's Gradle cache does.
  it('restores the Gradle home that main saved through setup-gradle alone, in every job that runs Gradle', () => {
    const text = new Map(PULL_REQUEST_JOBS.map((job) => {
      const [file, name] = job.split(' ');
      return [job, jobs(read(file!)).get(name!) ?? ''];
    }));
    const gradle = PULL_REQUEST_JOBS.filter((job) => text.get(job)!.includes('./gradlew'));
    assert.deepEqual(gradle, ['android-test.yml test-module', 'android-test.yml api-check', 'android.yml build-module', 'checks.yml checks', 'detekt.yml detekt']);
    const setUpBeforeGradle = (job: string): boolean => {
      const setUp = /^ +uses: gradle\/actions\/setup-gradle@/m.exec(text.get(job)!)?.index ?? Infinity;
      return setUp < text.get(job)!.indexOf('./gradlew');
    };
    assert.deepEqual(gradle.filter((job) => !setUpBeforeGradle(job)), []);
    assert.deepEqual(gradle.filter((job) => /^\s+cache:\s*['"]?gradle\b/m.test(text.get(job)!)), []);
  });
});

const WEBHOOK = '${{ secrets.SLACK_MOBILE_TEAM_ALERTS_WEBHOOK_URL }}';

const INTEGRATION_IN_RELEASE = 'integration-test / integration-test';
const E2E_IN_RELEASE = 'verify-e2e / e2e-tests';
const PAPARAZZI_IN_RELEASE = 'paparazzi-verify / verify';

describe('the nightly run', () => {
  const nightly = [
    { file: 'integration-test.yml', job: 'integration-test', checks: 'integration tests', workflows: ['integration-test.yml', `manual-release.yml=${INTEGRATION_IN_RELEASE}`] },
    { file: 'paparazzi-verify.yml', job: 'verify', checks: 'Paparazzi screenshot tests', workflows: ['paparazzi-verify.yml', `manual-release.yml=${PAPARAZZI_IN_RELEASE}`] },
    { file: 'verify-e2e.yml', job: 'e2e-tests', checks: 'end-to-end tests', workflows: ['verify-e2e.yml', `manual-release.yml=${E2E_IN_RELEASE}`] },
  ];
  const workflowsInput = (notify: string): string[] => {
    const input = /^ {6}workflows: (?:\|\n((?: {8}.+\n)+)|(.+)$)/m.exec(notify);
    return input?.[1] !== undefined ? input[1].trimEnd().split('\n').map((line) => line.trim()) : [input?.[2] ?? ''];
  };

  it('runs the integration tests, the Paparazzi screenshot tests and the end-to-end tests at 07:17 UTC in clerk/clerk-android, and nothing in a fork', () => {
    for (const { file, job } of nightly) {
      assert.match(triggers(read(file)), /^ {2}schedule:\n {4}- cron: "17 7 \* \* \*"$/m, `${file} runs at 07:17 UTC`);
      const condition = /^ {4}if: (.+)$/m.exec(jobs(read(file)).get(job) ?? '')?.[1] ?? 'true';
      assert.deepEqual(
        [evaluate(condition, { event: 'schedule' }), evaluate(condition, { event: 'schedule', repository: 'someone/clerk-android' })],
        [true, false],
        file,
      );
    }
  });

  it('counts a release as the last passing run of the integration tests, the Paparazzi screenshot tests or the end-to-end tests only by the name their job has in the release', () => {
    const name = (text: string, id: string): string => /^ {4}name: (.+)$/m.exec(text)?.[1] ?? id;
    const inRelease = (file: string, job: string): string => {
      const [callerId, caller] = [...jobs(read('manual-release.yml'))].find(([, text]) => new RegExp(`^ {4}uses: \\./\\.github/workflows/${file.replaceAll('.', '\\.')}$`, 'm').test(text)) ?? ['', ''];
      return `${name(caller, callerId)} / ${name(jobs(read(file)).get(job) ?? '', job)}`;
    };
    assert.deepEqual(
      [inRelease('integration-test.yml', 'integration-test'), inRelease('paparazzi-verify.yml', 'verify'), inRelease('verify-e2e.yml', 'e2e-tests')],
      [INTEGRATION_IN_RELEASE, PAPARAZZI_IN_RELEASE, E2E_IN_RELEASE],
    );
  });

  it('posts to Slack when a scheduled run fails, times out, or is cancelled, and not when it passes, when a fork skipped it, when a person started it, or when a release ran it', () => {
    for (const { file, job, checks, workflows } of nightly) {
      const notify = jobs(read(file)).get('notify') ?? '';
      assert.match(notify, /^ {4}uses: \.\/\.github\/workflows\/notify-nightly-failure\.yml$/m, `${file} notifies Slack`);
      assert.match(notify, new RegExp(`^ {4}needs: ${job}$`, 'm'));
      assert.match(notify, new RegExp(`^ {6}checks: ${checks}$`, 'm'));
      assert.deepEqual(workflowsInput(notify), workflows, `${file} names the workflows whose runs count as passing`);
      assert.deepEqual(permissions(notify), READ_RUNS_AND_PULLS, `${file} grants the notify workflow what it reads`);
      const condition = /^ {4}if: (.+)$/m.exec(notify)![1]!;
      assert.deepEqual(
        [
          evaluate(condition, { event: 'schedule', needs: { [job]: 'failure' } }),
          evaluate(condition, { event: 'schedule', needs: { [job]: 'cancelled' } }),
          evaluate(condition, { event: 'schedule', needs: { [job]: 'success' } }),
          evaluate(condition, { event: 'schedule', needs: { [job]: 'skipped' } }),
          evaluate(condition, { event: 'schedule', needs: { [job]: 'cancelled' }, cancelled: true }),
          evaluate(condition, { event: 'workflow_dispatch', needs: { [job]: 'failure' } }),
          evaluate(condition, { event: 'release', needs: { [job]: 'failure' } }),
        ],
        [true, true, false, false, true, false, false],
        file,
      );
    }
  });

  it('passes the mobile team alerts webhook to the shared notify workflow', () => {
    for (const { file } of nightly) {
      const notify = jobs(read(file)).get('notify') ?? '';
      assert.equal(/^ {4}secrets:\n((?: {6}.+\n)+)/m.exec(notify)?.[1], `      SLACK_MOBILE_TEAM_ALERTS_WEBHOOK_URL: ${WEBHOOK}\n`, file);
    }
  });
});

describe('the runners', () => {
  const BLACKSMITH = 'blacksmith-4vcpu-ubuntu-2404';
  const runsOn = (text: string, context: Context): string => {
    const label = /^ {4}runs-on: (.+)$/m.exec(text)?.[1] ?? '';
    return label.includes('needs.') ? label : String(setting(label, context));
  };

  it('are Blacksmith for the release checks a person waits on, and GitHub-hosted for the release jobs that tag, publish or post', () => {
    const labels = [...jobs(read('manual-release.yml'))].flatMap(([name, text]) => {
      const called = /^ {4}uses: \.\/\.github\/workflows\/(.+)$/m.exec(text)?.[1];
      if (called === undefined) return [`${name}: ${runsOn(text, { event: 'workflow_dispatch' })}`];
      const inputs = Object.fromEntries((/^ {4}with:\n((?: {6}.+\n)+)/m.exec(text)?.[1] ?? '').trim().split('\n').map((line) => {
        const [, key, value] = /^\s*([\w-]+): (.+)$/.exec(line)!;
        return [key!, value === 'true' ? true : value!];
      }));
      return [...jobs(read(called))].filter(([, job]) => /^ {4}runs-on:/m.test(job)).map(([job, jobText]) => `${name} / ${job}: ${runsOn(jobText, { event: 'workflow_call', inputs })}`);
    });
    assert.deepEqual(labels, [
      'authorize: ubuntu-latest',
      'prepare-release: ubuntu-latest',
      `verify: ${BLACKSMITH}`,
      `verify-e2e / prepare-host: ${BLACKSMITH}`,
      `verify-e2e / shard: ${BLACKSMITH}`,
      'verify-e2e / e2e-tests: ubuntu-latest',
      `integration-test / integration-test: ${BLACKSMITH}`,
      `paparazzi-verify / verify: ${BLACKSMITH}`,
      'create-release: ubuntu-latest',
      'cleanup-release-branch: ubuntu-latest',
      'publish: ubuntu-latest',
      'open-expo-android-release-pr: ubuntu-latest',
      'notify-slack: ubuntu-latest',
      'notify-blocked-release: ubuntu-latest',
    ]);
  });

  it('are GitHub-hosted, which costs this public repository nothing, for pull requests, pushes to main, the nightly run, the docs and remote sessions', () => {
    const labels = files.filter((file) => file !== 'manual-release.yml').flatMap((file) => [...jobs(read(file)).values()].flatMap((text) => /^ {4}runs-on:/m.test(text) ? [runsOn(text, { event: 'schedule' })] : []));
    assert.deepEqual([...new Set(labels)].sort(), ['${{ needs.plan.outputs.runner }}', 'ubuntu-24.04', 'ubuntu-26.04', 'ubuntu-latest']);
  });
});

describe('the Gradle state in the Actions cache', () => {
  const matrixEntries = (job: string): Record<string, string | boolean>[] => {
    const include = /^ {8}include:\n((?: {10}.+\n)+)/m.exec(job)?.[1];
    if (include === undefined) return [{}];
    return include.split(/^ {10}- /m).slice(1).map((entry) => Object.fromEntries(entry.split('\n').filter(Boolean).map((line) => {
      const [, key, raw] = /^\s*([\w-]+): (.+?)(?:\s+#.*)?$/.exec(line)!;
      const text = raw!.replace(/^"(.*)"$/, '$1');
      return [key!, text === 'true' ? true : text];
    })));
  };

  const saving = (ref: string, { jdk }: { jdk: boolean }): string[] =>
    files.flatMap((file) => [...jobs(read(file))].flatMap(([name, text]) => matrixEntries(text).flatMap((matrix) => {
      const context: Context = { event: 'push', ref, matrix };
      return text
        .split(/\n(?= +- (?:name|uses):)/)
        .filter((step) => {
          const input = (key: string): unknown => {
            const value = new RegExp(`^\\s+${key}: (.+)$`, 'm').exec(step)?.[1];
            if (value === 'true' || value === 'false') return value === 'true';
            return value === undefined ? undefined : setting(value, context);
          };
          // setup-java saves on a key miss from any ref unless cache-read-only is set, and cache-jdk saves the JDK too.
          if (/^ +(?:- )?uses: actions\/setup-java@/m.test(step)) return input('cache-read-only') !== true && (input('cache') !== undefined || (jdk && input('cache-jdk') === true));
          if (!/^ +(?:- )?uses: gradle\/actions\/setup-gradle@/m.test(step) || input('cache-disabled') === true) return false;
          // setup-gradle saves only from the default branch unless cache-read-only says otherwise.
          return input('cache-read-only') === undefined ? ref === 'refs/heads/main' : input('cache-read-only') !== true;
        })
        .map((step) => `${file} ${name}${typeof matrix.label === 'string' ? ` ${matrix.label}` : ''}: ${/- name: (.+)/.exec(step)?.[1] ?? /uses: (.+)/.exec(step)?.[1]}`);
    })));

  // GitHub keeps 10 GB per repository and evicts the least recently used entries first, which can be the state verify-remote sessions start from.
  it('is saved from main only by the slowest pull request jobs and the end-to-end tests, and nothing is saved from a pull request or a release tag, not even the JDK', () => {
    assert.deepEqual(saving('refs/heads/main', { jdk: false }), [
      'android-test.yml test-module source-api: Setup Gradle',
      'android-test.yml test-module source-ui-snapshots: Setup Gradle',
      'android-test.yml test-module source-ui-unit: Setup Gradle',
      'checks.yml checks: Set up Gradle',
      'detekt.yml detekt: Set up Gradle',
      'verify-e2e.yml prepare-host: Setup Gradle',
    ]);
    assert.deepEqual(saving('refs/pull/1148/merge', { jdk: true }), []);
    assert.deepEqual(saving('refs/tags/1.2.3', { jdk: true }), []);
  });
});

describe('the Slack message about a failed nightly run', () => {
  const SINCE = 'Merged since the <https://github.com/clerk/clerk-android/actions/runs/41|last passing run> (2026-10-13 07:17 UTC):\n• <https://github.com/clerk/clerk-android/pull/1097|#1097 Restore Credentials> · swolfand';
  const HEADLINE = ':red_circle: clerk/clerk-android nightly integration tests failed · <https://github.com/clerk/clerk-android/actions/runs/123|View the run>';
  const notify = jobs(read('notify-nightly-failure.yml')).get('notify') ?? '';
  const post = notify.split(/\n(?= {6}- )/).find((step) => step.includes('- name: Notify Slack')) ?? '';

  function notified(webhook: string, script: 'lists' | 'fails' = 'lists'): { status: number | null; stdout: string; node: string[]; posted: unknown } {
    const step = post.slice(post.indexOf('run: |') + 'run: |'.length).split('\n').map((line) => line.trim()).join('\n');
    const work = mkdtempSync(join(tmpdir(), 'ci-nightly-notify-'));
    mkdirSync(join(work, 'bin'));
    writeFileSync(join(work, 'bin', 'curl'), `#!/bin/sh\nwhile [ "$#" -gt 1 ]; do [ "$1" = --data ] && printf '%s' "$2" > "${work}/posted"; shift; done\necho "$1" > "${work}/url"\n`, { mode: 0o755 });
    const node = script === 'lists' ? `printf '%s\\n' '${SINCE}'` : `echo 'GET /actions/workflows/integration-test.yml/runs answered 403' >&2; exit 1`;
    writeFileSync(join(work, 'bin', 'node'), `#!/bin/sh\nprintf '%s\\n' "$@" > "${work}/node"\n${node}\n`, { mode: 0o755 });
    const ran = spawnSync('bash', ['-c', step], {
      env: {
        PATH: `${join(work, 'bin')}:${process.env.PATH}`,
        SLACK_MOBILE_TEAM_ALERTS_WEBHOOK_URL: webhook,
        CHECKS: 'integration tests',
        WORKFLOWS: `integration-test.yml\nmanual-release.yml=${INTEGRATION_IN_RELEASE}\n`,
        GITHUB_SERVER_URL: 'https://github.com',
        GITHUB_REPOSITORY: 'clerk/clerk-android',
        GITHUB_RUN_ID: '123',
      },
      encoding: 'utf8',
      timeout: 20_000,
    });
    let posted: unknown = null;
    try {
      posted = { url: readFileSync(join(work, 'url'), 'utf8').trim(), payload: JSON.parse(readFileSync(join(work, 'posted'), 'utf8')) };
    } catch {}
    let args: string[] = [];
    try {
      args = readFileSync(join(work, 'node'), 'utf8').split('\n').slice(0, -1);
    } catch {}
    rmSync(work, { recursive: true, force: true });
    return { status: ran.status, stdout: ran.stdout, node: args, posted };
  }

  it('names the checks that failed and the repository, links the run, and lists the pull requests merged since the last passing run', () => {
    assert.deepEqual(notified('https://hooks.slack.test/T/B/x'), {
      status: 0,
      stdout: '',
      node: ['.github/scripts/nightly-failure-message.mjs', 'integration-test.yml', `manual-release.yml=${INTEGRATION_IN_RELEASE}`],
      posted: { url: 'https://hooks.slack.test/T/B/x', payload: { text: `${HEADLINE}\n${SINCE}`, unfurl_links: false, unfurl_media: false } },
    });
  });

  it('still names the checks and links the run when the list of pull requests cannot be made', () => {
    assert.deepEqual(notified('https://hooks.slack.test/T/B/x', 'fails'), {
      status: 0,
      stdout: '::warning::Could not list the pull requests merged since the last passing run; the message has only its first line\n',
      node: ['.github/scripts/nightly-failure-message.mjs', 'integration-test.yml', `manual-release.yml=${INTEGRATION_IN_RELEASE}`],
      posted: { url: 'https://hooks.slack.test/T/B/x', payload: { text: HEADLINE, unfurl_links: false, unfurl_media: false } },
    });
  });

  it('posts even when the checkout of the script fails, and reads the runs and pull requests with only read access', () => {
    assert.deepEqual(
      { post: /^ {8}if: (.+)$/m.exec(post)?.[1], token: /^ {10}GITHUB_TOKEN: (.+)$/m.exec(post)?.[1], permissions: permissions(notify) },
      { post: 'always()', token: '${{ github.token }}', permissions: READ_RUNS_AND_PULLS },
    );
  });

  it('is skipped with a warning when the webhook secret is empty', () => {
    assert.deepEqual(notified(''), { status: 0, stdout: '::warning::SLACK_MOBILE_TEAM_ALERTS_WEBHOOK_URL is not configured; skipping Slack notification\n', node: [], posted: null });
  });

  it('posts to the webhook its caller passes', () => {
    const shared = read('notify-nightly-failure.yml');
    assert.deepEqual(
      { declared: /^ {4}secrets:\n((?: {6}.+\n)+)/m.exec(shared.slice(0, shared.indexOf('\njobs:')))?.[1], read: /^ {10}SLACK_MOBILE_TEAM_ALERTS_WEBHOOK_URL: (.+)$/m.exec(post)?.[1] },
      { declared: '      SLACK_MOBILE_TEAM_ALERTS_WEBHOOK_URL:\n        required: false\n', read: WEBHOOK },
    );
  });

  it('is posted when the whole nightly run was cancelled, since the caller alone decides whether it runs', () => {
    const condition = /^ {4}if: (.+)$/m.exec(notify)?.[1] ?? 'true';
    assert.deepEqual([evaluate(condition, { event: 'schedule' }), evaluate(condition, { event: 'schedule', cancelled: true })], [true, true]);
  });
});

describe('a release', () => {
  const release = jobs(read('manual-release.yml'));

  const integration = jobs(read('integration-test.yml')).get('integration-test') ?? '';
  const keyCheck = integration.split(/\n(?= {6}- )/).find((step) => step.includes('- name: Check that the integration tests have a key')) ?? '';

  it('runs the integration tests with only the key they need, and asks them to require it', () => {
    assert.equal(
      release.get('integration-test'),
      "  integration-test:\n    needs: [prepare-release]\n    if: always() && !cancelled() && (github.event_name == 'release' || needs.prepare-release.result == 'success')\n    uses: ./.github/workflows/integration-test.yml\n    with:\n      checkout_ref: ${{ needs.prepare-release.outputs.release_sha }}\n      require_key: true\n      runner: blacksmith-4vcpu-ubuntu-2404\n    secrets:\n      CLERK_INTEGRATION_TEST_PK: ${{ secrets.CLERK_INTEGRATION_TEST_PK }}\n",
    );
  });

  it('runs the integration test job whether a published release or a person started the release workflow', () => {
    const condition = /^ {4}if: (.+)$/m.exec(integration)?.[1] ?? 'true';
    assert.deepEqual([evaluate(condition, { event: 'release' }), evaluate(condition, { event: 'workflow_dispatch' })], [true, true]);
  });

  it('fails the integration tests when the release passes an empty key, instead of passing with every test skipped', () => {
    const condition = /^ {8}if: (.+)$/m.exec(keyCheck)?.[1] ?? 'false';
    const required = /^ {6}require_key: (true|false)$/m.exec(release.get('integration-test') ?? '')?.[1] === 'true';
    assert.deepEqual(
      [evaluate(condition, { event: 'release', inputs: { require_key: required } }), evaluate(condition, { event: 'schedule' }), evaluate(condition, { event: 'pull_request' })],
      [true, false, false],
    );
    const script = keyCheck.slice(keyCheck.indexOf('run: |') + 'run: |'.length).split('\n').map((line) => line.trim()).join('\n');
    const checked = (key: string) => {
      const ran = spawnSync('bash', ['-e', '-c', script], { env: { PATH: process.env.PATH, CLERK_INTEGRATION_TEST_PK: key }, encoding: 'utf8', timeout: 20_000 });
      return { status: ran.status, stdout: ran.stdout };
    };
    assert.deepEqual(
      [checked(''), checked('pk_test_Y2xlcmsuZXhhbXBsZS5jb20k')],
      [
        { status: 1, stdout: '::error title=Integration tests::The CLERK_INTEGRATION_TEST_PK secret is empty, so every integration test would be skipped.\n' },
        { status: 0, stdout: '' },
      ],
    );
  });

  it('runs the Paparazzi screenshot tests with no secrets', () => {
    assert.equal(
      release.get('paparazzi-verify'),
      "  paparazzi-verify:\n    needs: [prepare-release]\n    if: always() && !cancelled() && (github.event_name == 'release' || needs.prepare-release.result == 'success')\n    uses: ./.github/workflows/paparazzi-verify.yml\n    with:\n      checkout_ref: ${{ needs.prepare-release.outputs.release_sha }}\n      runner: blacksmith-4vcpu-ubuntu-2404\n",
    );
  });

  it('runs all four release gates on the prepared release commit for manual dispatches and on the tag commit for published releases', () => {
    for (const gate of ['verify', 'verify-e2e', 'integration-test', 'paparazzi-verify']) {
      const job = release.get(gate) ?? '';
      assert.match(job, /^ {4}needs: \[prepare-release\]$/m, gate);
      const condition = /^ {4}if: (.+)$/m.exec(job)?.[1] ?? 'true';
      assert.deepEqual(
        [
          evaluate(condition, { event: 'release', needs: { 'prepare-release': 'skipped' } }),
          evaluate(condition, { event: 'workflow_dispatch', needs: { 'prepare-release': 'success' } }),
          evaluate(condition, { event: 'workflow_dispatch', needs: { 'prepare-release': 'failure' } }),
          evaluate(condition, { event: 'workflow_dispatch', needs: { 'prepare-release': 'skipped' } }),
          evaluate(condition, { event: 'workflow_dispatch', needs: { 'prepare-release': 'success' }, cancelled: true }),
        ],
        [true, true, false, false, false],
        gate,
      );
    }
  });

  it('creates no release and publishes nothing unless prepare-release, the integration tests, and the Paparazzi screenshot tests pass', () => {
    assert.match(release.get('create-release') ?? '', /^ {4}needs: \[[^\]]*\bprepare-release\b[^\]]*\]$/m);
    assert.match(release.get('create-release') ?? '', /^ {4}needs: \[[^\]]*\bintegration-test\b[^\]]*\]$/m);
    assert.match(release.get('create-release') ?? '', /^ {4}needs: \[[^\]]*\bpaparazzi-verify\b[^\]]*\]$/m);
    const condition = /^ {4}if: (.+)$/m.exec(release.get('publish') ?? '')?.[1] ?? 'true';
    const needs = (integration: string, paparazzi: string, prepare = 'skipped', create = 'skipped') => ({
      'prepare-release': prepare,
      verify: 'success',
      'verify-e2e': 'success',
      'integration-test': integration,
      'paparazzi-verify': paparazzi,
      'create-release': create,
    });
    assert.deepEqual(
      [
        evaluate(condition, { event: 'release', needs: needs('success', 'success') }),
        evaluate(condition, { event: 'release', needs: needs('failure', 'success') }),
        evaluate(condition, { event: 'release', needs: needs('success', 'failure') }),
        evaluate(condition, { event: 'workflow_dispatch', needs: needs('success', 'success', 'success', 'success') }),
        evaluate(condition, { event: 'workflow_dispatch', needs: needs('success', 'success', 'failure', 'skipped') }),
        evaluate(condition, { event: 'workflow_dispatch', needs: needs('success', 'success', 'success', 'failure') }),
      ],
      [true, false, false, true, false, false],
    );
  });

  it('updates gradle.properties on a temporary release branch when version inputs are given, and validates bad inputs before running checks', () => {
    const prepare = release.get('prepare-release') ?? '';
    const step = prepare.split(/\n(?= {6}- )/).find((part) => part.includes('- name: Validate version inputs and prepare release commit')) ?? '';
    const script = step
      .slice(step.indexOf('run: |') + 'run: |'.length)
      .split('\n')
      .map((line) => line.replace(/^ {10}/, ''))
      .join('\n');

    function runPrepare({
      publish = ['true', 'true', 'false'],
      versions = ['', '', ''],
      hasPushToken = true,
      existingTags = [],
    }: {
      publish?: readonly [string, string, string];
      versions?: readonly [string, string, string];
      hasPushToken?: boolean;
      existingTags?: readonly string[];
    }) {
      const work = mkdtempSync(join(tmpdir(), 'prepare-release-'));
      const origin = join(work, 'origin.git');
      const repo = join(work, 'repo');
      const output = join(work, 'github-output');
      writeFileSync(output, '');

      const git = (args: string[], cwd: string) => {
        const res = spawnSync('git', args, { cwd, encoding: 'utf8', timeout: 20_000 });
        assert.equal(res.status, 0, `git ${args.join(' ')} failed: ${res.stderr}`);
        return res.stdout.trim();
      };

      git(['init', '--bare', origin], work);
      git(['clone', origin, repo], work);
      git(['config', 'user.name', 'Test'], repo);
      git(['config', 'user.email', 'test@example.com'], repo);
      writeFileSync(
        join(repo, 'gradle.properties'),
        'GROUP=com.clerk\nCLERK_API_VERSION=1.5.1\nCLERK_UI_VERSION=1.5.1\nCLERK_TELEMETRY_VERSION=1.1.2\n',
      );
      git(['add', 'gradle.properties'], repo);
      git(['commit', '-m', 'initial'], repo);
      git(['push', 'origin', 'HEAD:refs/heads/main'], repo);
      const baseSha = git(['rev-parse', 'HEAD'], repo);

      for (const tag of existingTags) {
        git(['tag', tag], repo);
        git(['push', 'origin', `refs/tags/${tag}`], repo);
      }

      const ran = spawnSync('bash', ['-c', script], {
        cwd: repo,
        env: {
          PATH: process.env.PATH,
          GITHUB_OUTPUT: output,
          PUBLISH_API: publish[0],
          PUBLISH_UI: publish[1],
          PUBLISH_TELEMETRY: publish[2],
          INPUT_API_VERSION: versions[0],
          INPUT_UI_VERSION: versions[1],
          INPUT_TELEMETRY_VERSION: versions[2],
          HAS_PUSH_TOKEN: hasPushToken ? 'true' : 'false',
        },
        encoding: 'utf8',
        timeout: 20_000,
      });

      const outputs = Object.fromEntries(
        readFileSync(output, 'utf8')
          .trim()
          .split('\n')
          .filter(Boolean)
          .map((line) => {
            const idx = line.indexOf('=');
            return [line.slice(0, idx), line.slice(idx + 1)];
          }),
      );
      const properties = readFileSync(join(repo, 'gradle.properties'), 'utf8');
      const remoteHeads = git(['ls-remote', '--heads', 'origin'], repo);
      const headMessage = git(['log', '-1', '--pretty=%s'], repo);
      const headAuthor = git(['log', '-1', '--pretty=%an <%ae>'], repo);
      const headSha = git(['rev-parse', 'HEAD'], repo);
      rmSync(work, { recursive: true, force: true });
      return { status: ran.status, stdout: ran.stdout, stderr: ran.stderr, outputs, properties, remoteHeads, headMessage, headAuthor, baseSha, headSha };
    }

    // 1. Bumping api + ui versions commits gradle.properties as clerk-cookie and pushes a temporary branch.
    const bumped = runPrepare({ versions: ['1.5.2', '1.5.2', ''] });
    assert.equal(bumped.status, 0, bumped.stdout + bumped.stderr);
    assert.notEqual(bumped.headSha, bumped.baseSha);
    assert.equal(bumped.outputs.release_sha, bumped.headSha);
    assert.equal(bumped.outputs.release_branch, 'release-sdk/v1.5.2');
    assert.equal(bumped.outputs.version_already_set, 'false');
    assert.equal(bumped.outputs.tag_name, 'v1.5.2');
    assert.equal(bumped.headMessage, 'chore(release): bump clerk-android to 1.5.2');
    assert.equal(bumped.headAuthor, 'clerk-cookie <cookie@clerk.dev>');
    assert.match(bumped.properties, /^CLERK_API_VERSION=1\.5\.2$/m);
    assert.match(bumped.properties, /^CLERK_UI_VERSION=1\.5\.2$/m);
    assert.match(bumped.properties, /^CLERK_TELEMETRY_VERSION=1\.1\.2$/m);
    assert.match(bumped.remoteHeads, /refs\/heads\/release-sdk\/v1\.5\.2/);

    // 2. Telemetry-only bump uses telemetry-v tag and branch.
    const telemetry = runPrepare({ publish: ['false', 'false', 'true'], versions: ['', '', '1.1.3'] });
    assert.equal(telemetry.status, 0, telemetry.stdout + telemetry.stderr);
    assert.equal(telemetry.outputs.tag_name, 'telemetry-v1.1.3');
    assert.equal(telemetry.outputs.release_branch, 'release-sdk/telemetry-v1.1.3');
    assert.equal(telemetry.headMessage, 'chore(release): bump clerk-android-telemetry to 1.1.3');
    assert.match(telemetry.properties, /^CLERK_API_VERSION=1\.5\.1$/m);
    assert.match(telemetry.properties, /^CLERK_TELEMETRY_VERSION=1\.1\.3$/m);

    // 3. Leaving versions blank keeps gradle.properties as-is and needs no push token.
    const unchanged = runPrepare({ versions: ['', '', ''], hasPushToken: false });
    assert.equal(unchanged.status, 0, unchanged.stdout + unchanged.stderr);
    assert.equal(unchanged.headSha, unchanged.baseSha);
    assert.equal(unchanged.outputs.version_already_set, 'true');
    assert.equal(unchanged.outputs.release_branch, '');
    assert.equal(unchanged.outputs.tag_name, 'v1.5.1');

    // 4. Rejects invalid SemVer, version for an unchecked module, missing push token, and colliding tags.
    assert.equal(runPrepare({ versions: ['v1.5.2', '', ''] }).status, 1);
    assert.equal(runPrepare({ publish: ['true', 'true', 'false'], versions: ['1.5.2', '1.5.2', '1.1.3'] }).status, 1);
    assert.equal(runPrepare({ versions: ['1.5.2', '1.5.2', ''], hasPushToken: false }).status, 1);
    assert.equal(runPrepare({ versions: ['1.5.2', '1.5.2', ''], existingTags: ['v1.5.2'] }).status, 1);
  });
});

describe('the alert about a blocked release', () => {
  const release = jobs(read('manual-release.yml'));
  const alert = release.get('notify-blocked-release') ?? '';
  const step = (text: string): string => {
    const post = text.split(/\n(?= {6}- )/).find((part) => part.includes('- name: Notify Slack')) ?? '';
    return post.slice(post.indexOf('run: |') + 'run: |'.length).split('\n').map((line) => line.trim()).join('\n');
  };
  const RUN = '<https://github.com/clerk/clerk-android/actions/runs/123|View the run>';
  const PASSED = { 'prepare-release': 'success', verify: 'success', 'verify-e2e': 'success', 'integration-test': 'success', 'paparazzi-verify': 'success', 'create-release': 'success' };

  function notified(
    webhook: string,
    needs: Readonly<Record<string, string>>,
    {
      event = 'workflow_dispatch',
      tag = '',
      preparedTag = '',
      inputs = ['true', 'true', 'true'],
      versionInputs = ['', ''],
      withScript = true,
      properties = 'GROUP=com.clerk\nCLERK_API_VERSION=1.2.3\nCLERK_UI_VERSION=1.2.3\nCLERK_TELEMETRY_VERSION=1.1.1\n',
    }: { event?: string; tag?: string; preparedTag?: string; inputs?: readonly string[]; versionInputs?: readonly [string, string]; withScript?: boolean; properties?: string | null } = {},
  ): { status: number | null; stdout: string; posted: unknown } {
    const work = mkdtempSync(join(tmpdir(), 'release-blocked-'));
    mkdirSync(join(work, 'bin'));
    mkdirSync(join(work, '.github', 'scripts'), { recursive: true });
    if (withScript) writeFileSync(join(work, '.github', 'scripts', 'nightly-failure-message.mjs'), readFileSync(join(WORKFLOWS, '..', 'scripts', 'nightly-failure-message.mjs')));
    if (properties !== null) writeFileSync(join(work, 'gradle.properties'), properties);
    writeFileSync(join(work, 'bin', 'curl'), `#!/bin/sh\nwhile [ "$#" -gt 1 ]; do [ "$1" = --data ] && printf '%s' "$2" > "${work}/posted"; shift; done\necho "$1" > "${work}/url"\n`, { mode: 0o755 });
    const ran = spawnSync('bash', ['-c', step(alert)], {
      cwd: work,
      env: {
        PATH: `${join(work, 'bin')}:${process.env.PATH}`,
        SLACK_MOBILE_TEAM_ALERTS_WEBHOOK_URL: webhook,
        GITHUB_EVENT_NAME: event,
        RELEASE_TAG: tag,
        PREPARED_TAG_NAME: preparedTag,
        PUBLISH_API: inputs[0]!,
        PUBLISH_UI: inputs[1]!,
        PUBLISH_TELEMETRY: inputs[2]!,
        INPUT_API_VERSION: versionInputs[0],
        INPUT_TELEMETRY_VERSION: versionInputs[1],
        NEEDS: JSON.stringify(Object.fromEntries(Object.entries(needs).map(([job, result]) => [job, { result, outputs: {} }])), null, 2),
        GITHUB_SERVER_URL: 'https://github.com',
        GITHUB_REPOSITORY: 'clerk/clerk-android',
        GITHUB_RUN_ID: '123',
      },
      encoding: 'utf8',
      timeout: 20_000,
    });
    let posted: unknown = null;
    try {
      posted = { url: readFileSync(join(work, 'url'), 'utf8').trim(), text: JSON.parse(readFileSync(join(work, 'posted'), 'utf8')).text };
    } catch {}
    rmSync(work, { recursive: true, force: true });
    return { status: ran.status, stdout: ran.stdout, posted };
  }

  it('posts when a gate fails or is cancelled, and not when the release passes, when no gate ran, or when a person cancels the run before a gate fails', () => {
    const condition = /^ {4}if: (.+)$/m.exec(alert)?.[1] ?? 'true';
    const blocked = { ...PASSED, 'create-release': 'skipped' };
    assert.deepEqual(
      [
        evaluate(condition, { event: 'workflow_dispatch', needs: { ...blocked, 'paparazzi-verify': 'failure' } }),
        evaluate(condition, { event: 'release', needs: { ...blocked, 'prepare-release': 'skipped', 'verify-e2e': 'cancelled' } }),
        evaluate(condition, { event: 'workflow_dispatch', needs: { ...PASSED, 'create-release': 'failure' } }),
        evaluate(condition, { event: 'workflow_dispatch', needs: { ...blocked, verify: 'failure', 'integration-test': 'cancelled' }, cancelled: true }),
        evaluate(condition, { event: 'workflow_dispatch', needs: PASSED }),
        evaluate(condition, { event: 'release', needs: { ...blocked, 'prepare-release': 'skipped' } }),
        evaluate(condition, { event: 'workflow_dispatch', needs: { ...blocked, verify: 'cancelled', 'verify-e2e': 'cancelled', 'integration-test': 'cancelled' }, cancelled: true }),
      ],
      [true, true, true, true, false, false, false],
    );
  });

  it('waits for the gates alone, reads only the repository contents, and holds up no job of the release', () => {
    assert.deepEqual(
      {
        needs: /^ {4}needs: (.+)$/m.exec(alert)?.[1],
        permissions: permissions(alert),
        waiting: [...release].filter(([, text]) => /^ {4}needs: .*\bnotify-blocked-release\b/m.test(text)).map(([name]) => name),
      },
      { needs: '[prepare-release, verify, verify-e2e, integration-test, paparazzi-verify, create-release]', permissions: ['contents: read'], waiting: [] },
    );
  });

  it('names the repository, the release tag and the gates that failed, and links the run', () => {
    const paparazzi = { ...PASSED, 'paparazzi-verify': 'failure', 'create-release': 'skipped' };
    assert.deepEqual(
      [
        notified('https://hooks.slack.test/T/B/x', paparazzi),
        notified('https://hooks.slack.test/T/B/x', paparazzi, { preparedTag: 'v1.2.5' }),
        notified('https://hooks.slack.test/T/B/x', { ...PASSED, 'prepare-release': 'failure', verify: 'skipped', 'verify-e2e': 'skipped', 'integration-test': 'skipped', 'paparazzi-verify': 'skipped', 'create-release': 'skipped' }, { versionInputs: ['1.2.6', ''] }),
        notified('https://hooks.slack.test/T/B/x', paparazzi, { event: 'release', tag: 'v1.2.4', inputs: ['', '', ''] }),
        notified('https://hooks.slack.test/T/B/x', { ...PASSED, 'create-release': 'failure' }, { inputs: ['false', 'false', 'true'] }),
      ].map(({ posted }) => (posted as { text: string } | null)?.text),
      [
        `:red_circle: clerk/clerk-android v1.2.3 release blocked: Paparazzi screenshot tests failed · ${RUN}`,
        `:red_circle: clerk/clerk-android v1.2.5 release blocked: Paparazzi screenshot tests failed · ${RUN}`,
        `:red_circle: clerk/clerk-android v1.2.6 release blocked: preparing the release failed · ${RUN}`,
        `:red_circle: clerk/clerk-android v1.2.4 release blocked: Paparazzi screenshot tests failed · ${RUN}`,
        `:red_circle: clerk/clerk-android telemetry-v1.1.1 release blocked: creating the GitHub release failed · ${RUN}`,
      ],
    );
  });

  it('reads the version as creating the release does, escapes the tag for Slack, and leaves out a version it cannot read', () => {
    const verify = { ...PASSED, verify: 'failure', 'create-release': 'skipped' };
    assert.deepEqual(
      [
        notified('https://hooks.slack.test/T/B/x', verify, { properties: 'CLERK_API_VERSION=1.2.3 \r\nCLERK_TELEMETRY_VERSION=1.1.1\r\n' }),
        notified('https://hooks.slack.test/T/B/x', verify, { properties: 'CLERK_TELEMETRY_VERSION=1.1.1\r\n', inputs: ['false', 'false', 'true'] }),
        notified('https://hooks.slack.test/T/B/x', verify, { event: 'release', tag: 'v1.2.4-<b>&<a>', inputs: ['', '', ''] }),
        notified('https://hooks.slack.test/T/B/x', verify, { properties: null }),
      ].map(({ posted }) => (posted as { text: string } | null)?.text),
      [
        `:red_circle: clerk/clerk-android v1.2.3 release blocked: unit tests and lint failed · ${RUN}`,
        `:red_circle: clerk/clerk-android telemetry-v1.1.1 release blocked: unit tests and lint failed · ${RUN}`,
        `:red_circle: clerk/clerk-android v1.2.4-&lt;b&gt;&amp;&lt;a&gt; release blocked: unit tests and lint failed · ${RUN}`,
        `:red_circle: clerk/clerk-android release blocked: unit tests and lint failed · ${RUN}`,
      ],
    );
  });

  it('still names the repository and links the run when the checkout failed, so neither the script nor the version is there', () => {
    assert.deepEqual(notified('https://hooks.slack.test/T/B/x', { ...PASSED, verify: 'failure', 'create-release': 'skipped' }, { withScript: false, properties: null }), {
      status: 0,
      stdout: '::warning::Could not name the release or the gates that stopped it; the message names neither\n',
      posted: { url: 'https://hooks.slack.test/T/B/x', text: `:red_circle: clerk/clerk-android release blocked · ${RUN}` },
    });
  });

  it('is skipped with a warning when the webhook secret is empty', () => {
    assert.deepEqual(notified('', { ...PASSED, verify: 'failure' }), { status: 0, stdout: '::warning::SLACK_MOBILE_TEAM_ALERTS_WEBHOOK_URL is not configured; skipping Slack notification\n', posted: null });
  });

  it('retries the post as the nightly alert does, since a second message costs less than a lost one', () => {
    const post = (text: string): string => text.slice(text.indexOf('curl '));
    assert.equal(post(step(alert)), post(step(jobs(read('notify-nightly-failure.yml')).get('notify') ?? '')));
  });
});

describe('the Paparazzi screenshot tests', () => {
  const steps = (jobs(read('paparazzi-verify.yml')).get('verify') ?? '').split(/\n(?= {6}- )/);
  const SNAPSHOT_STEPS = ['Verify Paparazzi snapshots', 'Record Paparazzi snapshots', 'Upload the recorded snapshots'];
  const ran = (context: Context): string[] =>
    SNAPSHOT_STEPS.filter((name) => {
      const step = steps.find((text) => text.includes(`- name: ${name}\n`));
      return step !== undefined && evaluate(/^ {8}if: (.+)$/m.exec(step)?.[1] ?? 'true', context);
    });

  it('verify the snapshots every night, before each release, and when a person starts them, and record them on the runner only when that person asks', () => {
    assert.deepEqual(
      [
        ran({ event: 'schedule' }),
        ran({ event: 'release' }),
        ran({ event: 'workflow_dispatch' }),
        ran({ event: 'workflow_dispatch', inputs: { record: false } }),
        ran({ event: 'workflow_dispatch', inputs: { record: true } }),
      ],
      [
        ['Verify Paparazzi snapshots'],
        ['Verify Paparazzi snapshots'],
        ['Verify Paparazzi snapshots'],
        ['Verify Paparazzi snapshots'],
        ['Record Paparazzi snapshots', 'Upload the recorded snapshots'],
      ],
    );
  });

  it('are compared with the committed images in the unit tests of every pull request and push to main, by the task that compares them every night, in two jobs that together run every test class once', () => {
    const gradle = (text: string): string => /^ {8}run: (\.\/gradlew .+)$/m.exec(text)?.[1] ?? '';
    const testModule = jobs(read('android-test.yml')).get('test-module') ?? '';
    const run = gradle(testModule.split(/\n(?= {6}- )/).find((text) => text.includes('- name: Run unit tests for ')) ?? '');
    const commands = [...testModule.matchAll(/^ {10}- module: ":source:ui"\n((?: {12}\w+: .+\n)+)/gm)].map(([, fields]) => {
      const matrix: Record<string, string> = { module: ':source:ui', ...Object.fromEntries([...fields!.matchAll(/^ {12}(\w+): "([^"]*)"/gm)].map(([, key, value]) => [key!, value!])) };
      return run.replaceAll(/\$\{\{ matrix\.(\w+) \}\}/g, (_, key: string) => matrix[key] ?? '');
    });
    const nightly = gradle(steps.find((text) => text.includes('- name: Verify Paparazzi snapshots\n')) ?? '');
    assert.deepEqual(
      [commands, nightly],
      [
        [
          "./gradlew :source:ui:verifyPaparazziDebug --tests 'com.clerk.snapshot.*' --build-cache --parallel",
          "./gradlew :source:ui:verifyPaparazziDebug --tests 'com.clerk.ui.*' --build-cache --parallel",
        ],
        './gradlew :source:ui:verifyPaparazziDebug --stacktrace',
      ],
    );
    const filters = commands.map((command) => new RegExp(`^${(/--tests '([^']+)'/.exec(command)?.[1] ?? '').replaceAll('.', '\\.').replaceAll('*', '.*')}$`));
    const sources = join(WORKFLOWS, '..', '..', 'source', 'ui', 'src', 'test', 'java');
    const classes = readdirSync(sources, { recursive: true, encoding: 'utf8' })
      .filter((file) => file.endsWith('.kt') && /@(?:org\.junit\.)?Test\b/.test(readFileSync(join(sources, file), 'utf8')))
      .map((file) => file.replace(/\.kt$/, '').replaceAll('/', '.'));
    assert.ok(classes.length > 100, `${classes.length} test classes found`);
    assert.deepEqual(classes.filter((name) => filters.filter((filter) => filter.test(name)).length !== 1), [], 'each test class runs in exactly one job');
    assert.doesNotMatch(readFileSync(join(WORKFLOWS, '..', '..', 'source', 'ui', 'build.gradle.kts'), 'utf8'), /\bexclude(?:Categories|TestsMatching)\b/, 'source/ui leaves no test out');
  });

  it('tell the author of a pull request how to record the images again when one no longer matches, in the words of the nightly run', () => {
    const testModule = (jobs(read('android-test.yml')).get('test-module') ?? '').split(/\n(?= {6}- )/);
    const REPORT_STEPS = ['Upload Paparazzi report', 'Add run summary'];
    const DELTA = 'source/ui/build/paparazzi/failures/debug/delta-com.clerk.snapshot.organizationprofile_OrganizationProfileSnapshotTest_organizationMembersInvitationsTab.png';
    const ui = { module: ':source:ui' };
    const reported = (context: Context): string[] =>
      REPORT_STEPS.filter((name) => {
        const step = testModule.find((text) => text.includes(`- name: ${name}\n`));
        return step !== undefined && evaluate(/^ {8}if: (.+)$/m.exec(step)?.[1] ?? 'true', context);
      });
    assert.deepEqual(
      [
        reported({ event: 'pull_request', matrix: ui, earlierStepFailed: true, runnerFiles: [DELTA] }),
        reported({ event: 'push', matrix: ui, earlierStepFailed: true, runnerFiles: [DELTA] }),
        reported({ event: 'pull_request', matrix: ui, earlierStepFailed: true, runnerFiles: [] }),
        reported({ event: 'pull_request', matrix: { module: ':source:api' }, earlierStepFailed: true, runnerFiles: [] }),
        reported({ event: 'pull_request', matrix: ui, earlierStepFailed: false, runnerFiles: [] }),
      ],
      [REPORT_STEPS, REPORT_STEPS, [], [], []],
    );
    const summary = (text: string): string => /- name: Add run summary\n(?: {8}if: .+\n)? {8}run: \|\n((?: {10}.*\n?)+)/.exec(text)?.[1] ?? '';
    const words = summary(testModule.find((text) => text.includes('- name: Add run summary\n')) ?? '');
    assert.match(words, /start the \*\*Paparazzi Verify\*\* workflow on your branch with \*\*record\*\* checked/);
    assert.equal(words, summary(steps.find((text) => text.includes('- name: Add run summary\n')) ?? ''));
  });

  it('upload the recorded images from the folder that holds the committed snapshots', () => {
    const upload = steps.find((text) => text.includes('- name: Upload the recorded snapshots\n')) ?? '';
    const path = /^ {10}path: (.+)$/m.exec(upload)?.[1] ?? '';
    assert.ok(path !== '' && readdirSync(join(WORKFLOWS, '..', '..', path)).some((file) => file.endsWith('.png')), `${path} holds the committed snapshots`);
  });
});

describe('the Slack posts of the workflows', () => {
  it('go to the mobile team alerts channel, so no workflow reads the old SLACK_WEBHOOK_URL secret', () => {
    assert.ok(files.includes('manual-release.yml'), files.join(', '));
    assert.deepEqual(files.filter((file) => /\bSLACK_WEBHOOK_URL\b/.test(read(file))), []);
  });
});

describe('the Slack announcement of a release', () => {
  const step = (jobs(read('manual-release.yml')).get('notify-slack') ?? '').split(/\n(?= {6}- )/).find((text) => text.includes('- name: Notify Slack')) ?? '';

  function announced(webhook: string): { status: number | null; stdout: string; posted: unknown } {
    const run = step.slice(step.indexOf('run: |') + 'run: |'.length);
    const work = mkdtempSync(join(tmpdir(), 'release-notify-'));
    mkdirSync(join(work, 'bin'));
    writeFileSync(join(work, 'bin', 'curl'), `#!/bin/sh\nwhile [ "$#" -gt 1 ]; do [ "$1" = --data ] && printf '%s' "$2" > "${work}/posted"; shift; done\necho "$1" > "${work}/url"\n`, { mode: 0o755 });
    const ran = spawnSync('bash', ['-c', run], {
      env: {
        PATH: `${join(work, 'bin')}:${process.env.PATH}`,
        SLACK_BOT_TOKEN: '',
        SLACK_CHANNEL_ID: '',
        SLACK_MOBILE_TEAM_ALERTS_WEBHOOK_URL: webhook,
        RELEASE_TAG: 'v1.2.3',
        RELEASE_URL: 'https://github.com/clerk/clerk-android/releases/tag/v1.2.3',
        PR_URL: '',
      },
      encoding: 'utf8',
      timeout: 20_000,
    });
    let posted: unknown = null;
    try {
      posted = { url: readFileSync(join(work, 'url'), 'utf8').trim(), payload: JSON.parse(readFileSync(join(work, 'posted'), 'utf8')).text };
    } catch {}
    rmSync(work, { recursive: true, force: true });
    return { status: ran.status, stdout: ran.stdout, posted };
  }

  it('reads the mobile team alerts webhook', () => {
    assert.equal(/^ {10}SLACK_MOBILE_TEAM_ALERTS_WEBHOOK_URL: (.+)$/m.exec(step)?.[1], WEBHOOK);
  });

  it('posts the release to that webhook when the repository has no Slack bot token', () => {
    assert.deepEqual(announced('https://hooks.slack.test/T/B/x'), {
      status: 0,
      stdout: '::warning::SLACK_BOT_TOKEN and SLACK_CHANNEL_ID are not configured; falling back to webhook release notification\n',
      posted: { url: 'https://hooks.slack.test/T/B/x', payload: 'Clerk Android SDK v1.2.3 has been released' },
    });
  });
});
