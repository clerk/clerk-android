import { runPassword } from '@clerk/internal-mobile-e2e/specs/support/clerk';
import { middleOf } from '../../compose.ts';
import { test, expect } from '../../fixtures.ts';

test('a second Change password sheet stays open after a successful password change', async ({ host, screen }) => {
  const user = await host.seedUser({ password: true });
  const newPassword = runPassword(host.runId);
  await host.launch({ signedInAs: user });
  await host.tap(middleOf(screen.getByTestId('clerk.userButton.profile')));
  await host.tap(screen.getByTestId('clerk.userProfile.row.security'));
  const changePassword = screen.getByText('Change password', { exact: true });
  await expect(changePassword).toBeVisible({ timeout: 20_000 });

  await host.evidence('change the password, then open Change password again', async () => {
    await host.tap(changePassword);
    await expect(screen.getByText('Current password')).toBeVisible({ timeout: 20_000 });
    await host.fill(screen.getByRole('textbox'), user.password!);
    await host.tap(screen.getByText('Next', { exact: true }));
    await expect(screen.getByText('Confirm password')).toBeVisible({ timeout: 20_000 });
    await host.fill(screen.getByRole('textbox').first(), newPassword);
    await host.fill(screen.getByRole('textbox').last(), newPassword);
    await host.tap(screen.getByText('Save', { exact: true }));
    await expect(screen.getByText('Update password')).toHaveCount(0, { timeout: 30_000 });
    await expect(changePassword).toBeVisible({ timeout: 20_000 });

    await host.tap(changePassword);
    await expect(screen.getByText('Current password')).toBeVisible({ timeout: 20_000 });
    await host.fill(screen.getByRole('textbox'), newPassword);
    await host.tap(screen.getByText('Next', { exact: true }));
    await expect(screen.getByText('Confirm password')).toBeVisible({ timeout: 20_000 });
    await new Promise((resolve) => setTimeout(resolve, 3_000));
    await expect(screen.getByText('Confirm password')).toBeVisible();
    await expect(screen.getByText('Update password')).toBeVisible();
    await host.screenshot('second-change-password-sheet');
  });
});
