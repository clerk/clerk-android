package com.clerk.ui.reverification

import com.clerk.api.Clerk
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.session.FactorAgeEstimate
import com.clerk.api.session.ReverificationConfig
import com.clerk.api.session.ReverificationRequiredException
import com.clerk.api.session.SessionVerification
import com.clerk.api.session.reverificationRequiredOrNull

/**
 * Runs [block], and when it fails because the action needs the user to verify their identity again,
 * shows Clerk's reverification screen and runs [block] once more after the user verifies.
 *
 * A failure asks for reverification when [reverificationRequiredOrNull] recognizes it: Clerk's
 * `session_reverification_required` API error, or a [ReverificationRequiredException] that your own
 * networking code returns for your backend's reverification response. The screen opens over the
 * activity your app shows, so you can call this from a ViewModel or any other code, with or without
 * Compose.
 *
 * ```kotlin
 * val result = Clerk.reverify { user.delete() }
 * if ((result as? ClerkResult.Failure)?.throwable is ReverificationCancellationException) {
 *   // The user closed the reverification screen.
 * }
 * ```
 *
 * @return The result of running [block] again after the user verifies. When the user closes the
 *   screen, or a different session becomes active before [block] runs again, a failure whose
 *   [ClerkResult.Failure.throwable] is a [ReverificationCancellationException]. A failure with an
 *   [IllegalStateException] when it asks for reverification and no one is signed in, and with an
 *   [IllegalArgumentException] when it asks with a [ReverificationRequiredException] whose
 *   [ReverificationConfig.Custom] has a level Clerk doesn't know or an `afterMinutes` that isn't
 *   positive. Otherwise, the result of the first run: when it doesn't ask for reverification, or
 *   when your app shows no activity to open the screen over.
 */
public suspend fun <T : Any, E : Any> Clerk.reverify(
  block: suspend () -> ClerkResult<T, E>
): ClerkResult<T, E> = Reverifier.shared.run { _ -> block() }

/**
 * Runs [block], and when it fails because the action needs the user to verify their identity again,
 * shows Clerk's reverification screen and runs [block] once more, passing it what happened on the
 * screen.
 *
 * It works like the [reverify] whose block takes no argument, and also tells [block] when the user
 * reset their password on the screen. The first run gets `null`. The second run gets the screen's
 * [ReverificationResult], so [block] can send [ReverificationResult.PasswordReset.newPassword] in
 * place of a password the reset replaced.
 *
 * ```kotlin
 * val result = Clerk.reverifyPassingResult { reverification ->
 *   val current = reverification?.passwordReset?.newPassword ?: form.currentPassword
 *   user.updatePassword(currentPassword = current, newPassword = form.newPassword)
 * }
 * ```
 *
 * @return What the [reverify] whose block takes no argument returns.
 */
public suspend fun <T : Any, E : Any> Clerk.reverifyPassingResult(
  block: suspend (ReverificationResult?) -> ClerkResult<T, E>
): ClerkResult<T, E> = Reverifier.shared.run(block)

/**
 * Asks the user to verify their identity again, unless they already did within [reverification].
 *
 * Unless the user surely verified within [reverification], it shows Clerk's reverification screen
 * over the activity your app shows, and returns once the user verifies. Call it before a sensitive
 * step, so the user verifies before your app sends the request instead of after your backend
 * rejects it.
 *
 * The session token counts verification ages in whole minutes, so this call assumes the oldest age
 * the token allows. It can show the screen while [com.clerk.api.session.Session.checkAuthorization]
 * with [reverification] is still `true`, and for a one-minute requirement it shows the screen
 * almost every time.
 *
 * When the user resets their password on the screen, the result's
 * [ReverificationResult.passwordReset] holds the new password, so your app doesn't send the old one
 * afterwards.
 *
 * ```kotlin
 * if (Clerk.reverify(ReverificationConfig.Strict) is ClerkResult.Success) {
 *   showDeleteAccountForm()
 * }
 * ```
 *
 * @return Success with what happened on the screen when the user has verified within
 *   [reverification], or with a [ReverificationResult] whose [ReverificationResult.passwordReset]
 *   is `null` when they already had and no screen showed. When the user closes the screen, or a
 *   different session becomes active while it shows, a failure whose
 *   [ClerkResult.Failure.throwable] is a [ReverificationCancellationException]. A failure with an
 *   [IllegalArgumentException] when [reverification] is a [ReverificationConfig.Custom] whose level
 *   is unknown or whose `afterMinutes` isn't positive, and with an [IllegalStateException] when no
 *   one is signed in or your app shows no activity to open the screen over.
 */
public suspend fun Clerk.reverify(
  reverification: ReverificationConfig
): ClerkResult<ReverificationResult, Nothing> = Reverifier.shared.verify(reverification)

/**
 * The [ClerkResult.Failure.throwable] that [reverify] returns when the user closes the
 * reverification screen before verifying, or when a different session becomes active while it
 * shows.
 */
public class ReverificationCancellationException internal constructor() :
  Exception("The user closed reverification before verifying their identity.")

internal val ClerkResult.Failure<*>.isReverificationCancelled: Boolean
  get() = throwable is ReverificationCancellationException

internal fun <T : Any, E : Any> withRetryFlag(
  block: suspend (isRetry: Boolean) -> ClerkResult<T, E>
): suspend () -> ClerkResult<T, E> {
  var runs = 0
  return { block(runs++ > 0) }
}

internal data class SignedInIdentity(val clientId: String?, val sessionId: String?)

internal sealed interface ReverificationOutcome {
  data class Verified(val result: ReverificationResult = ReverificationResult()) :
    ReverificationOutcome

  data object Cancelled : ReverificationOutcome

  data object NotPresented : ReverificationOutcome
}

internal class Reverifier(
  private val currentIdentity: () -> SignedInIdentity,
  private val present:
    suspend (SessionVerification.Level, SignedInIdentity) -> ReverificationOutcome,
  private val isSatisfied: (ReverificationConfig, SignedInIdentity) -> Boolean = { _, _ -> false },
) {
  suspend fun verify(
    reverification: ReverificationConfig
  ): ClerkResult<ReverificationResult, Nothing> {
    val identity = currentIdentity()
    val level = reverification.levelOrNull
    return when {
      level == null -> ClerkResult.unknownFailure(IllegalArgumentException(UNSUPPORTED_MESSAGE))
      identity.sessionId == null ->
        ClerkResult.unknownFailure(IllegalStateException(NOT_SIGNED_IN_MESSAGE))
      isSatisfied(reverification, identity) ->
        if (currentIdentity() == identity) ClerkResult.success(ReverificationResult())
        else cancelled()
      else ->
        when (val outcome = present(level, identity)) {
          is ReverificationOutcome.Verified ->
            if (currentIdentity() == identity) ClerkResult.success(outcome.result) else cancelled()
          ReverificationOutcome.Cancelled -> cancelled()
          ReverificationOutcome.NotPresented ->
            ClerkResult.unknownFailure(IllegalStateException(NOT_PRESENTED_MESSAGE))
        }
    }
  }

  suspend fun <T : Any, E : Any> run(
    block: suspend (ReverificationResult?) -> ClerkResult<T, E>
  ): ClerkResult<T, E> {
    val identity = currentIdentity()
    val first = block(null)
    val required = (first as? ClerkResult.Failure)?.reverificationRequiredOrNull()
    val level = required?.levelOrNull
    return when {
      required == null -> first
      level == null -> ClerkResult.unknownFailure(IllegalArgumentException(UNSUPPORTED_MESSAGE))
      identity.sessionId == null ->
        ClerkResult.unknownFailure(IllegalStateException(NOT_SIGNED_IN_MESSAGE))
      currentIdentity() != identity -> cancelled()
      else ->
        when (val outcome = present(level, identity)) {
          is ReverificationOutcome.Verified ->
            if (currentIdentity() == identity) block(outcome.result) else cancelled()
          ReverificationOutcome.Cancelled -> cancelled()
          ReverificationOutcome.NotPresented -> first
        }
    }
  }

  private fun cancelled(): ClerkResult.Failure<Nothing> =
    ClerkResult.unknownFailure(ReverificationCancellationException())

  companion object {
    private const val UNSUPPORTED_MESSAGE =
      "Clerk can't reverify with this requirement because its level or age isn't one Clerk supports."
    private const val NOT_SIGNED_IN_MESSAGE = "You need to be signed in to verify your identity."
    private const val NOT_PRESENTED_MESSAGE =
      "Clerk couldn't show reverification because the app shows no activity to open it over."

    val shared =
      Reverifier(
        currentIdentity = ::currentSignedInIdentity,
        present = ReverificationPresenter.shared::present,
        isSatisfied = { reverification, identity ->
          Clerk.session
            ?.takeIf { it.id == identity.sessionId }
            ?.checkAuthorization(reverification, FactorAgeEstimate.OLDEST_POSSIBLE) == true
        },
      )
  }
}

internal fun currentSignedInIdentity(): SignedInIdentity =
  SignedInIdentity(clientId = Clerk.clientFlow.value?.id, sessionId = Clerk.session?.id)

internal val ReverificationRequiredException.levelOrNull: SessionVerification.Level?
  get() {
    val reverification = reverification ?: return SessionVerification.Level.SECOND_FACTOR
    return reverification.levelOrNull
  }

internal val ReverificationConfig.levelOrNull: SessionVerification.Level?
  get() =
    when (this) {
      ReverificationConfig.StrictMfa -> SessionVerification.Level.MULTI_FACTOR
      ReverificationConfig.Strict,
      ReverificationConfig.Moderate,
      ReverificationConfig.Lax -> SessionVerification.Level.SECOND_FACTOR
      is ReverificationConfig.Custom ->
        level.takeIf { it != SessionVerification.Level.UNKNOWN && afterMinutes > 0 }
    }
