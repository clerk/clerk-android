package com.clerk.api.network.serialization

import com.clerk.api.magiclink.NativeMagicLinkError
import com.clerk.api.network.model.error.ClerkErrorResponse

/**
 * Thrown by [getOrThrow] when the result is a [ClerkResult.Failure].
 *
 * The SDK's own functions report failures through [ClerkResult] and don't throw this exception.
 *
 * [message] holds the API's error message when there is one. [cause] is the failure's
 * [ClerkResult.Failure.throwable].
 *
 * @property failure The failure this exception was created from. Read [ClerkResult.Failure.error]
 *   from it when the error isn't a [ClerkErrorResponse], such as a [NativeMagicLinkError].
 */
public class ClerkException internal constructor(public val failure: ClerkResult.Failure<*>) :
  Exception(failure.exceptionMessage(), failure.throwable) {

  /** The API error, or `null` when the failure has none or has an error of another type. */
  public val error: ClerkErrorResponse?
    get() = failure.error as? ClerkErrorResponse

  /** The HTTP status code, or `null` when the failure didn't come from an HTTP response. */
  public val code: Int?
    get() = failure.code

  /** The kind of failure. */
  public val errorType: ClerkResult.Failure.ErrorType
    get() = failure.errorType
}

private fun ClerkResult.Failure<*>.exceptionMessage(): String =
  when (val error = error) {
    is ClerkErrorResponse -> error.errors.firstOrNull()?.let { it.longMessage ?: it.message }
    is NativeMagicLinkError -> error.message ?: error.reasonCode
    else -> null
  }
    ?: throwable?.message
    ?: listOfNotNull("Clerk call failed:", errorType.name, code?.toString()).joinToString(" ")
