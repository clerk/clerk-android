# Sign in with an email code

An existing user enters their email, gets a one-time code, and signs in with the code. On an instance that also offers the email link, the sign-in starts on the link unless the app passes `AuthView(preferredEmailStrategy = Strategy.EmailCode)`.

## Sub-features

- `complete` reaches the email code screen for an existing test user straight from Continue, stays on it, types `424242`, and lands signed in.
- `preferred-email-strategy` turns the email link on beside the email code. With no preferred email strategy the sign-in starts on the email link. With the email code preferred it starts on the code, and a user with a password still starts on the password.

## How to get to it (user POV)

- Open sign-in, type the email, tap Continue. On the standard instance a user with no password lands on the email code screen ("Check your email"). Type the code.
- With the email link on, the same steps land on the email-link screen. From the home's `Sign in preferring the email code` they land on the email code screen.

## Driving it with verify

Preconditions:

- The spec seeds a `+clerk_test` user on the standard instance and launches with `authMode: 'signIn'`, then taps `e2e.auth.signInFullScreen`.

- **Request code.** Run `e2e-tests/bin/control-clerk-android run sign-in-email-code/complete`. It fills `clerk.auth.start.identifier`, taps `clerk.auth.start.continue`, expects `clerk.auth.signIn.code`, and expects it still on screen 3 seconds later, with the email on the code screen. Screenshot `code-screen`.
- **Complete.** After the code screen it fills `CLERK_TEST_CODE` and waits for the home to show `Signed in as` the seeded user's email with that user's ID. Screenshot `signed-in`.
- **Proof.** The spec passes, and screenshot `signed-in` shows the home with the seeded user's email and ID.
- **Preferred email strategy.** Run `e2e-tests/bin/control-clerk-android run sign-in-email-code/preferred-email-strategy`. Each of its three tests sets `auth_email.sign_in_strategies` and `auth_email.verification_strategies` to the email code and the email link with `host.useSettings`, seeds a user, and launches with `authMode: 'signIn'`. The first taps `e2e.auth.signIn`, continues with the email, expects `Open email app`, and expects it still on screen 3 seconds later, with the email on the email-link screen. Screenshot `no-preference`. The second taps `e2e.auth.signInPreferringEmailCode`, continues with the email, expects `clerk.auth.signIn.code` with the email, and expects it still on screen 3 seconds later. Screenshot `email-code-preferred`. It then fills `CLERK_TEST_CODE` and waits for the home to show the user signed in. The third seeds the user with a password, taps `e2e.auth.signInPreferringEmailCode`, continues with the email, and expects `clerk.auth.signIn.password`. Screenshot `email-code-preferred-with-password`.

## Gotchas

- The spec checks the code field a second time after 3 seconds. A sign-in that shows the code screen for a moment and then leaves it would pass a single visibility check.
- The standard instance has the email link off, because a test address gets no mail, so a run has no link to follow. With the link on, AuthView opens the email-link screen first. It has the same title as the code screen, "Check your email", and no code field, so `clerk.auth.signIn.code` tells them apart. A spec that needs the link sets `auth_email.sign_in_strategies` and `auth_email.verification_strategies` with `host.useSettings`.
- The email-link screen has no test tag of its own, so `preferred-email-strategy` finds it by the visible text `Open email app`.
- `preferred-email-strategy` never follows the link, so it proves which screen the sign-in starts on and nothing past the email-link screen.
