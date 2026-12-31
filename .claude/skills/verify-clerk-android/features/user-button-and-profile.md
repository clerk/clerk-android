# User button and profile

A signed-in user opens their profile from UserButton, sees their own account, and can sign out, change the password, or delete the account.

## Sub-features

- `user-button` opens UserProfileView for the signed-in user from the home UserButton.
- `sections-and-back` opens Manage account and Security from the profile, and returns to the profile with back from each.
- `add-account` opens AuthView from the profile's `Add account` row.
- `sign-out` ends the session from the home `Sign out` button.
- `sign-out-profile` ends the session from the profile's `Sign out` row.
- `change-password` changes the password from the profile's Security screen, then opens `Change password` again.
- `delete-account` deletes the account from the profile's Security screen.

## How to get to it (user POV)

- Tap the avatar UserButton on the signed-in home screen. System back on the profile's first screen closes the profile and shows the home again (`handleUserProfileBack` in `UserProfileView.kt`), and so does its close button, `clerk.dismissButton`, which shows while the profile is dismissible, as it is from UserButton (`UserProfileDismissButton.kt`). Tap it with `middleOf`. No committed spec presses either.
- Tap `Sign out` on the home screen, or the `Sign out` row in the profile.
- Open the profile, tap `Security`, tap `Change password`, enter the current password, tap `Next`, enter the new password twice, and tap `Save`.
- Open the profile, tap `Security`, tap `Delete account`, type `DELETE`, and tap `Delete account` in the sheet.

## Driving it with verify

Preconditions:

- Each test seeds a `+clerk_test` user on the standard instance and signs in with a ticket on the home (`host.launch({ signedInAs })`). The launch lands when the home shows that user's email and user ID.

- **Profile.** Run `e2e-tests/bin/control-clerk-android run user-button-and-profile/profile`. The first test taps `clerk.userButton.profile` and expects `Edit profile`. Screenshot `user-button-profile`. It taps `clerk.userProfile.row.manageAccount` and expects the user's email. Screenshot `profile`.
- **Sections and back.** The second test seeds a user with a phone. It taps `clerk.userButton.profile` and expects `Edit profile`. Screenshot `profile-before-sections`. It taps `clerk.userProfile.row.manageAccount` and expects the user's email, `PHONE NUMBER`, the user's number as Clerk formats it, and `CONNECTED ACCOUNTS`. It presses back and expects `Edit profile`. It taps `clerk.userProfile.row.security`, expects `ACTIVE DEVICES`, presses back, and expects `Edit profile` with no `ACTIVE DEVICES`. Screenshots `manage-account-sections` and `profile-after-back`.
- **Add account.** The third test opens the profile the same way, taps `clerk.userProfile.row.addAccount`, and expects `clerk.auth.start.continue`. Screenshot `add-account`.
- **Sign out.** The fourth test taps `e2e.auth.signOut` and waits for the home to show `Signed out` with no user ID and no session ID, then expects `e2e.auth.signIn`. Screenshot `signed-out`.
- **Sign out from the profile.** The fifth test opens the profile, taps `clerk.userProfile.row.signOut`, and waits for the same signed-out home. The profile closes when the user is gone. Screenshot `signed-out-from-profile`.
- **Change password.** Run `e2e-tests/bin/control-clerk-android run user-button-and-profile/change-password`. The spec seeds a user with a password, opens the profile, and taps `clerk.userProfile.row.security`. It taps `Change password`, types the seeded password into the sheet's one text box, and taps `Next`. It expects `Confirm password`, types the run's password into both text boxes, taps `Save`, and waits until no `Update password` shows. It then taps `Change password` again, types the new password, taps `Next`, and expects `Confirm password` and `Update password` both now and three seconds later. Screenshot `second-change-password-sheet`.
- **Delete account.** Run `e2e-tests/bin/control-clerk-android run user-button-and-profile/delete-account`. The spec launches with `authMode: 'signIn'`, opens the profile, taps `clerk.userProfile.row.security`, and taps `Delete account`. It expects the sheet's warning, `Are you sure you want to delete your account? This action is permanent and irreversible.`, types `DELETE` into the one text box of the sheet, and taps the sheet's `Delete account` button. It waits for the home to show `Signed out`. It then taps `e2e.auth.signIn`, enters the deleted user's email, taps `clerk.auth.start.continue`, and expects `Couldn't find your account.`. Screenshot `account-deleted`.
- **Proof.** `specs/features/user-button-and-profile/profile.e2e.ts`, `change-password.e2e.ts`, and `delete-account.e2e.ts` pass. The video shows the home naming the seeded user before each test opens the profile, and `Signed out` after each sign-out.

## Gotchas

- `Edit profile`, the section headers of Manage account, `ACTIVE DEVICES`, and the user's email address on the profile have no test tag, so those checks use text.
- The Security row opens a list of active devices with the public IP address and city of the machine that runs the emulator. The video of a run shows it, and so does the `second-change-password-sheet` screenshot of `change-password.e2e.ts`, which the sheet covers only below that list. No other spec takes a screenshot while that list is on screen.
- The Security screen and the delete sheet have no test tags. `Delete account` is the text of the row on the Security screen, and of both the title and the button of the sheet. The screen tree leaves out what a sheet covers, so the text matches one node before the sheet opens and two after. The spec taps the row while it is the only match and the button with `.last()`. The confirmation field is the only `textbox` in the sheet. The button stays disabled until the field holds `DELETE`.
- The password sheets have no test tags. `Change password` is the row on the Security screen, `Update password` the title of both sheets, and `Current password` and `Confirm password` the labels of their fields. The fields are found by role: one `textbox` on the current-password sheet, and `.first()` and `.last()` on the new-password sheet. `Save` stays disabled until both fields hold the same text.
- A new-password sheet that closes by itself leaves the Security screen as it was, so `change-password.e2e.ts` checks the second sheet again after three seconds. A sheet that opens and then closes by itself would pass a single visibility check.
- A sign-out that Clerk accepts keeps the client, so the home's `Client ID` (`e2e.auth.clientId`) is the same before and after it. No committed spec asserts on it.
- `Signed out` after a deletion looks the same as after a sign-out. The sign-in attempt with the deleted email is what shows that the account is gone. It needs `authMode: 'signIn'`, because the default mode would start a sign-up for an unknown email.
- `Couldn't find your account.` shows in a message at the bottom of the sign-in screen that closes itself after a few seconds. It is Clerk's wording, so a change of it fails the spec.
- A new application has reverification on, and the Platform API has no setting for it. Clerk still accepts the deletion without another verification, however long after the sign-in, because FAPI doesn't ask native clients to reverify. To see the reverification screen on deletion, patch the deletion call as the last item under Gotchas in [Session reverification](./session-reverification.md) describes. That page's own spec drives the host's form, not the prebuilt screen, so it doesn't show the screen on deletion.
- `clerk.userButton.profile` is the clickable icon button itself, with the avatar inside it. agent-device refuses a plain tap on it with "no parent-owned touch point outside its interactive descendants", so tap it with `host.tap(middleOf(locator))`, and `middleOf` is in `specs/compose.ts`.
- `Edit profile` is also the title of the screen it opens, so on its own it does not show that the profile's first screen is up.
- Ticket sign-in is a shortcut, not the feature. It is fine here because this feature is not about authentication.
- The host shows a spinner while the ticket sign-in runs. `host.launch` returns once the home shows the user, and fails with the reason when the sign-in fails.
