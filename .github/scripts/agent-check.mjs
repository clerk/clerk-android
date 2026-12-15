import { execFileSync, spawnSync } from 'node:child_process';
import fs from 'node:fs';
import { fileURLToPath } from 'node:url';

const SDK_MODULES = [
  { dir: 'source/api', project: ':source:api', test: 'testDebugUnitTest' },
  { dir: 'source/ui', project: ':source:ui', test: 'verifyPaparazziDebug' },
  { dir: 'source/telemetry', project: ':source:telemetry', test: 'testDebugUnitTest' },
];

const APP_MODULES = [
  { dir: 'e2e', project: ':e2e', test: 'testDebugUnitTest' },
  { dir: 'workbench', project: ':workbench', test: 'compileDebugKotlin' },
  { dir: 'samples/quickstart', project: ':samples:quickstart', test: 'compileDebugKotlin' },
  { dir: 'samples/custom-flows', project: ':samples:custom-flows', test: 'compileDebugKotlin' },
  { dir: 'samples/linear-clone', project: ':samples:linear-clone', test: 'compileDebugKotlin' },
  { dir: 'samples/prebuilt-ui', project: ':samples:prebuilt-ui', test: 'compileDebugKotlin' },
];

const DETEKT_RULES = { dir: 'config/detekt-rules', project: ':detekt-rules', test: 'test' };

const BUILD_INPUTS = [
  /^gradle\//,
  /^buildSrc\//,
  /^config\/detekt\//,
  /^[^/]+\.gradle\.kts$/,
  /^gradle\.properties$/,
  /^gradlew(\.bat)?$/,
];

const MODULE_BUILD_FILES = /^source\/[^/]+\/(build\.gradle\.kts|consumer-rules\.pro)$/;

const STRINGS = /^source\/ui\/src\/main\/res\/values[^/]*\/strings\.xml$/;
const SCRIPTS = /^\.github\/(scripts|workflows)\//;
const E2E_RUNNER = /^(e2e-tests|\.claude\/skills)\//;

const inside = (file, dir) => file === dir || file.startsWith(`${dir}/`);

export function plan(changedFiles, { all = false } = {}) {
  const everything = all || changedFiles.some(file => BUILD_INPUTS.some(input => input.test(file)));
  const touched = module => everything || changedFiles.some(file => inside(file, module.dir));

  const gradle = new Set();
  const kotlinChanged = everything || changedFiles.some(file => /\.kts?$/.test(file));
  if (kotlinChanged) gradle.add('spotlessCheck');

  for (const module of SDK_MODULES.filter(touched)) {
    gradle.add(`${module.project}:detekt`);
    gradle.add(`${module.project}:detektDebug`);
    gradle.add(`${module.project}:lint`);
    gradle.add(`${module.project}:${module.test}`);
    gradle.add(`${module.project}:apiCheck`);
  }
  for (const module of [...APP_MODULES, DETEKT_RULES].filter(touched)) {
    gradle.add(`${module.project}:detekt`);
    gradle.add(`${module.project}:${module.test}`);
  }
  if (everything || changedFiles.some(file => MODULE_BUILD_FILES.test(file))) {
    gradle.add('verifyPublishedArtifacts');
  }

  const node = [];
  if (all || changedFiles.some(file => SCRIPTS.test(file))) {
    node.push(['--test', '.github/scripts/*.test.mjs']);
  }

  return {
    gradle: [...gradle],
    node,
    e2eRunner: all || changedFiles.some(file => E2E_RUNNER.test(file)),
    translations: all || changedFiles.some(file => STRINGS.test(file)),
  };
}

function git(...args) {
  return execFileSync('git', args, { encoding: 'utf8' }).trim();
}

function changedFiles(base) {
  const committed = git('diff', '--name-only', `${base}...HEAD`);
  const working = git('diff', '--name-only', 'HEAD');
  const untracked = git('ls-files', '--others', '--exclude-standard');
  return [...new Set([committed, working, untracked].join('\n').split('\n').filter(Boolean))];
}

function run(command, args) {
  console.log(`\n$ ${command} ${args.join(' ')}`);
  return spawnSync(command, args, { stdio: 'inherit' }).status === 0;
}

function main(argv) {
  const all = argv.includes('--all');
  const baseIndex = argv.indexOf('--base');
  const base = baseIndex >= 0 ? argv[baseIndex + 1] : 'origin/main';
  process.chdir(git('rev-parse', '--show-toplevel'));

  const files = all ? [] : changedFiles(base);
  const steps = plan(files, { all });
  const nothing =
    steps.gradle.length === 0 && steps.node.length === 0 && !steps.e2eRunner && !steps.translations;
  if (nothing) {
    console.log(`No checks apply to the files changed since ${base}.`);
    return 0;
  }

  const results = [];
  if (steps.gradle.length > 0) {
    results.push(run('./gradlew', [...steps.gradle, '--build-cache', '--parallel', '--continue']));
  }
  for (const args of steps.node) results.push(run('node', args));
  if (steps.e2eRunner) {
    results.push(run('npm', ['ci', '--prefix', 'e2e-tests']));
    results.push(run('npm', ['test', '--prefix', 'e2e-tests']));
    results.push(run('npm', ['run', 'typecheck', '--prefix', 'e2e-tests']));
  }
  if (steps.translations) {
    results.push(run('node', ['.github/scripts/stale-translations.mjs', base]));
  }

  const passed = results.every(Boolean);
  console.log(passed ? '\nAll checks passed.' : '\nSome checks failed. Read the output above.');
  return passed ? 0 : 1;
}

if (process.argv[1] !== undefined && fs.realpathSync(process.argv[1]) === fileURLToPath(import.meta.url)) {
  process.exit(main(process.argv.slice(2)));
}
