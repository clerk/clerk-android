import assert from 'node:assert/strict';
import { describe, it } from 'node:test';

import { plan } from './agent-check.mjs';

describe('plan', () => {
  it('runs nothing when no file changed', () => {
    assert.deepEqual(plan([]), { gradle: [], node: [], e2eRunner: false, translations: false });
  });

  it('checks only the SDK module whose sources changed', () => {
    const { gradle } = plan(['source/api/src/main/kotlin/com/clerk/api/Clerk.kt']);
    assert.deepEqual(gradle, [
      'spotlessCheck',
      ':source:api:detekt',
      ':source:api:detektDebug',
      ':source:api:testDebugUnitTest',
      ':source:api:apiCheck',
    ]);
  });

  it('verifies Paparazzi snapshots for the UI module', () => {
    assert.ok(plan(['source/ui/src/main/java/com/clerk/ui/A.kt']).gradle.includes(':source:ui:verifyPaparazziDebug'));
  });

  it('checks every module when a build input changed', () => {
    const { gradle } = plan(['gradle/libs.versions.toml']);
    for (const project of [':source:api', ':source:ui', ':source:telemetry', ':e2e', ':workbench', ':detekt-rules']) {
      assert.ok(gradle.includes(`${project}:detekt`), project);
    }
  });

  it('does not treat a module directory prefix as a match', () => {
    assert.deepEqual(plan(['e2e-tests/src/cli.ts']).gradle, []);
  });

  it('skips spotless when no Kotlin file changed', () => {
    assert.ok(!plan(['source/ui/src/main/res/values/strings.xml']).gradle.includes('spotlessCheck'));
  });

  it('checks translations when a strings file changed', () => {
    assert.equal(plan(['source/ui/src/main/res/values-de/strings.xml']).translations, true);
    assert.equal(plan(['source/ui/src/main/res/values/colors.xml']).translations, false);
  });

  it('checks translations with --all', () => {
    assert.equal(plan([], { all: true }).translations, true);
  });

  it('checks every module when the Gradle wrapper changed', () => {
    assert.ok(plan(['gradlew']).gradle.includes(':source:api:apiCheck'));
    assert.ok(plan(['gradlew.bat']).gradle.includes(':source:ui:apiCheck'));
  });

  it('runs the e2e runner tests when a skill page changed', () => {
    assert.equal(plan(['.claude/skills/verify-clerk-android/SKILL.md']).e2eRunner, true);
  });

  it('runs the e2e runner and script tests for their own changes', () => {
    const steps = plan(['e2e-tests/src/cli.ts', '.github/scripts/github.mjs']);
    assert.equal(steps.e2eRunner, true);
    assert.deepEqual(steps.node, [['--test', '.github/scripts/*.test.mjs']]);
  });
});
