import { copyFileSync, existsSync, mkdirSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { run } from '@clerk/internal-mobile-e2e/core/exec';
import { withoutClerkKeys } from '@clerk/internal-mobile-e2e/core/keys';
import { remoteBackend } from '@clerk/internal-mobile-e2e/core/remote/backend';
import { VerifyFailure, type HostAdapter, type ScratchPath } from '@clerk/internal-mobile-e2e/core/types';
import { localAndroidBackend } from './platform/android/local.ts';
import { AVD_NAME, resolveJavaHome, sdkRoot } from './platform/android/sdk.ts';
import { APK, ASSEMBLE_HOST, BUILD_INPUTS } from './host-app.ts';
import { APP_ID, app } from '../specs/app.ts';

const PACKAGE_DIR = fileURLToPath(new URL('../', import.meta.url));
const WORKTREE = fileURLToPath(new URL('../../', import.meta.url));
const GITHUB_REPO = 'clerk/clerk-android';

export const host: HostAdapter = {
  repo: 'clerk-android',
  cli: 'e2e-tests/bin/control-clerk-android',
  platforms: ['android'],
  githubRepo: GITHUB_REPO,
  appId: app.id,
  buildInputs: () => BUILD_INPUTS,
  async build(platform, key, into) {
    const prebuilt = process.env.VERIFY_PREBUILT_APK?.trim();
    if (prebuilt) {
      if (!existsSync(prebuilt)) {
        throw new VerifyFailure(
          'NOT_READY',
          `VERIFY_PREBUILT_APK does not exist: ${prebuilt}`,
          'build or restore the e2e APK first, or unset VERIFY_PREBUILT_APK',
        );
      }
      mkdirSync(into, { recursive: true });
      const path = join(into, 'e2e-debug.apk') as ScratchPath;
      copyFileSync(prebuilt, path);
      return { platform, key, appId: APP_ID, path, source: 'local' };
    }
    const java = resolveJavaHome();
    if (!java.ok) throw new VerifyFailure('NOT_READY', java.detail, java.fix);
    const result = await run('./gradlew', ASSEMBLE_HOST, { cwd: WORKTREE, env: { ...withoutClerkKeys(process.env), JAVA_HOME: java.home, ANDROID_HOME: sdkRoot() } });
    if (result.code !== 0) {
      const tail = `${result.stdout}\n${result.stderr}`.split('\n').filter((line) => line.trim().length > 0).slice(-15).join('\n');
      throw new VerifyFailure('BUILD_FAILED', `./gradlew :e2e:assembleDebug exited ${result.code}:\n${tail}`, 'fix the build error above, then rerun {cli} up');
    }
    mkdirSync(into, { recursive: true });
    const path = join(into, 'e2e-debug.apk') as ScratchPath;
    copyFileSync(join(WORKTREE, APK), path);
    return { platform, key, appId: APP_ID, path, source: 'local' };
  },
  backends: [
    localAndroidBackend(),
    remoteBackend({
      platform: 'android',
      repo: GITHUB_REPO,
      workflow: 'verify-remote.yml',
      sessionsDir: join(PACKAGE_DIR, '.verify', 'remote'),
      runner: 'ubuntu-24.04',
      plumbingRunner: 'ubuntu-latest',
      device: AVD_NAME,
      idleMinutes: 15,
      capMinutes: 60,
      requirement: 'a pushed branch and access to GitHub Actions on clerk/clerk-android',
    }),
  ],
};
