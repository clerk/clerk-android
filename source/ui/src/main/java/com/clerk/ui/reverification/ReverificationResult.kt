package com.clerk.ui.reverification

/**
 * What happened on Clerk's reverification screen, returned by [reverify].
 *
 * @property passwordReset The password the user set on the screen, or `null` when they verified
 *   without resetting it. The screen offers a reset when Clerk rejects the user's current password,
 *   for example because it was found in a data breach. Once the user resets it, the old password no
 *   longer works, so a request that sends the password it had before the screen, such as a form's
 *   current password, should send [PasswordReset.newPassword] instead.
 */
public data class ReverificationResult(val passwordReset: PasswordReset? = null) {
  /**
   * A password the user reset on the reverification screen.
   *
   * @property newPassword The password the user set.
   * @property signOutOfOtherSessions Whether the user chose to sign out of their other sessions
   *   when they reset it.
   */
  public data class PasswordReset(val newPassword: String, val signOutOfOtherSessions: Boolean) {
    override fun toString(): String =
      "PasswordReset(newPassword=****, signOutOfOtherSessions=$signOutOfOtherSessions)"
  }
}
