import assert from 'node:assert/strict';
import { existsSync, readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, it } from 'node:test';
import { verbs } from '@clerk/internal-mobile-e2e/core/verbs';

const SKILL = join(import.meta.dirname, '..', '..', '.claude', 'skills', 'verify-clerk-android');
const FEATURES = join(import.meta.dirname, '..', 'specs', 'features');
const COMMAND = /control-clerk-android ([a-z-]+)([^`\n#]*)/g;

const skillPages = (): readonly (readonly [string, string])[] =>
  readdirSync(SKILL, { recursive: true, encoding: 'utf8' })
    .filter((file) => file.endsWith('.md'))
    .map((file) => [file, readFileSync(join(SKILL, file), 'utf8')] as const);

const commands = (): readonly { readonly page: string; readonly verb: string; readonly args: readonly string[] }[] =>
  skillPages().flatMap(([page, text]) =>
    [...text.matchAll(COMMAND)].map((match) => ({ page, verb: match[1]!, args: match[2]!.trim().split(/\s+/).filter(Boolean) })),
  );

const runTargets = (args: readonly string[]): readonly string[] => {
  const targets: string[] = [];
  for (const arg of args) {
    if (arg.startsWith('-') || arg === '|') break;
    if (/[<>[\]]/.test(arg) || arg.endsWith('.e2e.ts') || arg === '...') continue;
    targets.push(arg);
  }
  return targets;
};

const specExists = (target: string): boolean =>
  existsSync(join(FEATURES, target)) || existsSync(join(FEATURES, `${target}.e2e.ts`));

describe('the verify-clerk-android skill pages', () => {
  it('name only verbs the CLI has', () => {
    const unknown = commands()
      .filter(({ verb }) => !(verb in verbs))
      .map(({ page, verb }) => `${page}: ${verb}`);
    assert.deepEqual(unknown, []);
  });

  it('run only specs that exist', () => {
    const missing = commands()
      .filter(({ verb }) => verb === 'run')
      .flatMap(({ page, args }) => runTargets(args).filter((target) => !specExists(target)).map((target) => `${page}: ${target}`));
    assert.deepEqual(missing, []);
  });

  it('have a page for every feature with specs', () => {
    const pages = new Set(readdirSync(join(SKILL, 'features')).map((file) => file.replace(/\.md$/, '')));
    const features = readdirSync(FEATURES, { withFileTypes: true })
      .filter((entry) => entry.isDirectory())
      .map((entry) => entry.name);
    assert.deepEqual(features.filter((feature) => !pages.has(feature)), []);
  });
});
