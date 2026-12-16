# Session reverification

A signed-in user who can't reverify with their password, such as one whose password showed up in a breach, reverifies the session with a reset password code sent to their verified email address instead. The same step sets a new password. This recipe drives the SDK's API through a small form of the `:e2e` host's own, not the prebuilt reverification screen that `Clerk.reverify` opens, which no committed recipe covers yet. The prebuilt views also wrap every Clerk API call that FAPI gates behind reverification in `Clerk.reverify`, in UserProfileView, OrganizationProfileView's delete, and AuthView's session tasks and biometric enrollment. The screen doesn't open from them yet, because FAPI doesn't ask native clients to reverify, so seeing it there takes a local patch that makes a call return `session_reverification_required`, as the last item under Gotchas describes.

## Sub-features

- `reset-password-code` starts a first-factor reverification, sends a reset password code to the user's email with `Session.sendResetPasswordEmailCode`, verifies it with `Session.verifyWithResetPasswordEmailCode` and a new password, and then signs in again with the new password.

## How to get to it (user POV)

- Sign in and tap `Reverify with a reset code` on the home. The screen has `Send reset code`, then the address the code went to, a code field, a new password field, and `Verify and set password`. A completed reverification returns to the home.
- The home's `Reverify 1FA` (`e2e.home.reverify.firstFactor`) opens the prebuilt screen through `Clerk.reverifyPassingResult`, around an action that asks for a first factor on its first run, so the screen opens however fresh the session is. `Require 1FA` (`e2e.home.requireRecentFirstFactor`) calls `Clerk.reverify` with a first factor within the last minute. That call always opens the screen at the requirement's level, the way clerk-js opens its modal, so it opens even right after a sign-in. The line under them (`e2e.home.reverificationResult`) then reads `Reverified`, `Reverified with a new password` when the user reset their password on the screen, or `Reverification cancelled`.

## Driving it with verify

Preconditions:

- The spec seeds a `+clerk_test` user with `host.seedUser({ password: true })` and signs in with a ticket. It declares no settings. The server offers `reset_password_email_code` in a reverification's `supported_first_factors` for every user with a password, unless the instance turns off password reverification, which the standard settings do not.

- **Send the code.** Run `e2e-tests/bin/control-clerk-android run session-reverification`. The spec taps `e2e.home.resetPasswordReverification`, then `verify.resetPasswordReverification.sendCode`. The form calls `Session.startVerification` at the first-factor level, picks the `reset_password_email_code` factor, and calls `Session.sendResetPasswordEmailCode` with its email address ID. It shows `verify.resetPasswordReverification.sentTo` only when both returned success. Screenshot `reset-code-sent`.
- **Verify and set the password.** The spec fills `verify.resetPasswordReverification.code` with `CLERK_TEST_CODE` and `verify.resetPasswordReverification.newPassword` with `runPassword(host.runId)`, then taps `verify.resetPasswordReverification.verify`. The form returns to the home only when the verification's status is `complete`, so `host.expectSignedInAs(user)` proves it. Screenshot `reverified`.
- **Sign in with the new password.** The spec signs out, opens `Sign in full screen`, fills `clerk.auth.start.identifier` with the user's email, taps `clerk.auth.start.continue`, fills `clerk.auth.signIn.password` with the new password, and taps `clerk.auth.signIn.continue`. The home shows the same user. The run never set that password any other way, so this proves the reverification set it. Screenshot `signed-in-with-new-password`.
- **Proof.** `specs/features/session-reverification/reset-password-code.e2e.ts` passes.

## States a spec cannot reach

- **A password reset on the prebuilt screen.** `ReverificationFactorViewModel.kt` (`isResetPasswordFactor`) offers the reset only after Clerk rejects the password as breached or compromised, which a seeded user's generated password never is. A local patch that makes `Session.verifyWithPassword` return `form_password_pwned` for one fixed password reaches it, and the home then reads `Reverified with a new password` after the reset code. After such a reset, the change password screen in UserProfileView (`UserProfileChangePasswordViewModel.kt`) reloads the user instead of sending the change again, because Clerk already saved the reset password, as clerk-js does. Reaching that also takes a patch that makes the first `User.updatePassword` return `session_reverification_required`.

## Gotchas

- A reverification error shows in `verify.resetPasswordReverification.error`, and the form stays on screen. When the server does not offer the strategy, the error reads `Reverification does not offer reset_password_email_code.`
- A status of `needs_second_factor` also shows as an error, because the form has no second-factor step. The standard instance does not require MFA, so the spec does not reach it.
- Screenshots blank the password field.
- To see the prebuilt screen open from a gated call, patch `source/api` on your machine and never commit the patch. In `buildHttpClient` in `source/api/src/main/kotlin/com/clerk/api/network/ClerkApi.kt`, add an OkHttp interceptor that answers the call under test, such as `DELETE /v1/me` for deleting the account, with a 403 response and the body `{"errors": [{"code": "session_reverification_required", "message": "Reverification required"}]}`, without sending the request to Clerk. Once a response to `POST /v1/client/sessions/{id}/verify`, or to its `attempt_first_factor` or `attempt_second_factor`, has a verification `status` of `complete`, let the call through, so the retry after the screen reaches Clerk. The start request can already return `complete`, and then the screen closes without sending an attempt. Then drive the call from the prebuilt view in a spec of your own, such as tapping `Delete account` on the profile's Security screen, which [User button and profile](./user-button-and-profile.md) drives, and the reverification screen opens before the call's result. The committed specs don't open the screen this way, and this recipe's spec drives the host's own form instead. Say in the pull request what the patch changed and which builds used it.
