import '@clerk/internal-mobile-e2e/testing/git-env';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, it } from 'node:test';

const workflow = readFileSync(join(import.meta.dirname, '..', '..', '.github', 'workflows', 'verify-e2e.yml'), 'utf8');
const triggers = workflow.slice(workflow.indexOf('\non:\n'), workflow.indexOf('\npermissions:'));
const jobs = workflow.split(/\n(?= {2}[\w-]+:\n)/);
const job = (name: string): string => jobs.find((text) => text.startsWith(`  ${name}:\n`)) ?? '';

function runs(jobName: string, context: { event: string; repository?: string }): boolean {
  const raw = (/^ {4}if: (.+)$/m.exec(job(jobName))?.[1] ?? 'true').replace(/^\$\{\{ (.+) \}\}$/, '$1');
  const condition = raw
    .replaceAll('always()', 'true')
    .replaceAll('cancelled()', 'false')
    .replaceAll('github.event_name', JSON.stringify(context.event))
    .replaceAll('github.repository', JSON.stringify(context.repository ?? 'clerk/clerk-android'))
    .replaceAll(' != ', ' !== ')
    .replaceAll(' == ', ' === ');
  return new Function(`return ${condition};`)() as boolean;
}

describe('when the end-to-end tests run', () => {
  it('run every night at 07:17 UTC, before each release, and when a person starts them', () => {
    assert.match(triggers, /^ {2}schedule:\n {4}- cron: "17 7 \* \* \*"$/m);
    assert.match(triggers, /^ {2}workflow_call:$/m);
    assert.match(triggers, /^ {2}workflow_dispatch:$/m);
  });

  it('run on the schedule only in clerk/clerk-android, so that the nightly run of a fork does nothing', () => {
    for (const name of ['prepare-host', 'shard', 'e2e-tests']) {
      assert.ok(job(name).length > 0, `the workflow has a ${name} job`);
      assert.deepEqual(
        [
          runs(name, { event: 'schedule' }),
          runs(name, { event: 'schedule', repository: 'someone/clerk-android' }),
          runs(name, { event: 'workflow_dispatch' }),
          runs(name, { event: 'workflow_dispatch', repository: 'someone/clerk-android' }),
        ],
        [true, false, true, true],
        name,
      );
    }
  });
});

describe('a step that hangs', () => {
  it('ends at the time limit of its own step, well before the time limit of the job', () => {
    const shard = job('shard');
    const steps = shard.split(/\n(?= {6}- name: )/).filter((step) => /"\$CLI" (up|run) /.test(step));
    assert.deepEqual(
      {
        job: Number(/^ {4}timeout-minutes: (\d+)$/m.exec(shard)?.[1]),
        steps: steps.map((step) => [/- name: (.+)/.exec(step)?.[1], Number(/^ {8}timeout-minutes: (\d+)$/m.exec(step)?.[1])]),
      },
      { job: 30, steps: [['Build the e2e host and boot an emulator', 10], ['Run the end-to-end tests', 15]] },
    );
  });
});
