package com.clerk.api.network.serialization

import com.clerk.api.configuration.connectivity.NetworkConnectivityMonitor
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.error.firstMessage
import java.io.IOException
import kotlin.reflect.KClass

private const val NETWORK_ERROR_MESSAGE =
  "No internet connection detected. Please check your network connection and try again."

/**
 * ClerkResult is a sealed interface used throughout the Clerk SDK to represent the result of an API
 * call. It provides a type-safe and non-exceptional way to handle either a successful response with
 * data or a failure with error details.
 *
 * All consumer facing functions return [ClerkResult] values. This interface allows for pattern
 * matching with [Success] and [Failure] cases using Kotlin's `when` expression.
 *
 * [Success] contains the successfully retrieved data, while [Failure] wraps error information such
 * as HTTP status codes, API errors, or unexpected failures. This design ensures predictable error
 * handling and avoids checked exceptions.
 *
 * # Failure policy
 *
 * A function that returns [ClerkResult] reports every failure through [Failure] rather than
 * throwing:
 * - Server and transport errors keep the API error, HTTP status code, or throwable.
 * - Invalid arguments (for example a DSL builder block that leaves out a required value) and
 *   resources missing data the call needs are reported as [Failure.ErrorType.API] failures with a
 *   [ClerkErrorResponse] that carries a descriptive error code and message.
 * - Unexpected exceptions from the platform (Credential Manager, Play Integrity, I/O) are reported
 *   as [Failure.ErrorType.UNKNOWN] failures with the exception in [Failure.throwable].
 * - Flows that document a specific exception type for a failure, such as a dismissed or superseded
 *   browser flow, report it as [Failure.ErrorType.UNKNOWN] with that exception in
 *   [Failure.throwable].
 *
 * Two things still propagate as exceptions: coroutine cancellation
 * ([kotlin.coroutines.cancellation.CancellationException]), so structured concurrency keeps
 * working, and calling the SDK before `Clerk.initialize` has configured it, which throws
 * [IllegalStateException] because it is a setup error rather than a runtime failure.
 *
 * Use [map], [mapError], [flatMap] and [fold] to transform results without unpacking them. Use
 * [getOrThrow] to get the value directly and handle failures as a [ClerkException].
 *
 * # Usage Example
 *
 * ```kotlin
 * // Example: Creating a sign-in
 * scope.launch {
 *     val email = "user@example.com"
 *     when (val result = ClerkApi().signIn(email)) {
 *         is ClerkResult.Success -> {
 *             val signIn = result.value.response
 *             // Proceed with the sign-in flow based on available factors
 *             val firstFactor = signIn.supportedFirstFactors.firstOrNull()
 *             // Handle first factor preparation
 *         }
 *         is ClerkResult.Failure -> {
 *             // Handle sign-in failure using error, code, or throwable
 *             val errorMessage = result.error?.firstMessage() ?: "Unknown error"
 *         }
 *     }
 * }
 * ```
 */
public sealed interface ClerkResult<out T : Any, out E : Any> {

  /** A successful result with the data available in [value]. */
  public class Success<out T : Any>
  public constructor(public val value: T, tags: Map<KClass<*>, Any>) : ClerkResult<T, Nothing> {
    public val tags: Map<KClass<*>, Any> = tags.toUnmodifiableMap()

    public fun withTags(tags: Map<KClass<*>, Any>): Success<T> {
      return Success(value, tags)
    }
  }

  /** A unified failure type that contains all necessary error information. */
  public class Failure<out E : Any>
  public constructor(
    public val error: E?,
    public val throwable: Throwable? = null,
    public val code: Int? = null,
    public val errorType: ErrorType = ErrorType.UNKNOWN,
    tags: Map<KClass<*>, Any> = emptyMap(),
  ) : ClerkResult<Nothing, E> {
    public val tags: Map<KClass<*>, Any> = tags.toUnmodifiableMap()

    public fun withTags(tags: Map<KClass<*>, Any>): Failure<E> {
      return Failure(error, throwable, code, errorType, tags)
    }

    public enum class ErrorType {
      API, // For ClerkAPI failures
      HTTP, // For HTTP failures
      UNKNOWN, // For unknown/network failures
    }
  }

  public companion object {
    private const val OK = 200
    private val HTTP_SUCCESS_RANGE = OK..299
    // Any non-2xx status OkHttp can surface (it parses three-digit codes). The call adapter returns
    // an HTTP failure for every one of them, and SSO/external-account flows re-wrap those failures
    // with httpFailure(), so it must accept the same set or those flows throw.
    private val HTTP_STATUS_RANGE = 100..999
    private val HTTP_ERROR_BODY_RANGE = 400..599

    /** Returns a new [Success] with given [value]. */
    public fun <T : Any> success(value: T): Success<T> = Success(value, emptyMap())

    /** Returns a new [Failure] with HTTP error details. */
    public fun <E : Any> httpFailure(code: Int, error: E? = null): Failure<E> {
      checkHttpFailureCode(code)
      return Failure(error, null, code, Failure.ErrorType.HTTP)
    }

    /** Returns a new [Failure] with API error details. */
    public fun <E : Any> apiFailure(error: E? = null): Failure<E> =
      Failure(error, null, null, Failure.ErrorType.API)

    /** Returns a new [Failure] with unknown error details. */
    public fun unknownFailure(throwable: Throwable): Failure<Nothing> =
      Failure(null, throwable, null, Failure.ErrorType.UNKNOWN)

    internal fun hasHttpErrorBody(code: Int): Boolean = code in HTTP_ERROR_BODY_RANGE

    internal fun checkHttpFailureCode(code: Int) {
      require(code !in HTTP_SUCCESS_RANGE) { "Status code '$code' is a successful HTTP response." }
      require(code in HTTP_STATUS_RANGE) {
        "Status code '$code' is not a HTTP failure response. Must be a non-2xx code in 100..999."
      }
    }
  }
}

/**
 * Convenience function to extract the first error message from a [ClerkResult.Failure] containing a
 * [ClerkErrorResponse]. Returns `null` if the error is not a [ClerkErrorResponse] or if there are
 * no error messages.
 */
public fun ClerkResult.Failure<ClerkErrorResponse>.shortErrorMessageOrNull(): String? =
  this.error?.firstMessage()

/**
 * Convenience function to extract a user-facing error message from a [ClerkResult.Failure].
 *
 * API-provided messages take precedence. I/O failures that occur while the device is offline use a
 * connectivity-specific message, while all other failures fall back to a generic message.
 */
public val ClerkResult.Failure<ClerkErrorResponse>.errorMessage: String
  get() =
    this.error?.errors?.firstOrNull()?.longMessage
      ?: this.error?.firstMessage()
      ?: if (this.throwable is IOException && !NetworkConnectivityMonitor.isCurrentlyConnected()) {
        NETWORK_ERROR_MESSAGE
      } else {
        "Error occurred with unknown message."
      }

internal fun ClerkResult.Failure<*>.logSummary(): String {
  val errors = (error as? ClerkErrorResponse)?.errors.orEmpty()
  val details =
    errors
      .joinToString("; ") { "${it.code}: ${it.message}" }
      .ifEmpty { throwable?.javaClass?.simpleName }
  return listOfNotNull(errorType.name, code?.toString(), details).joinToString(" ")
}
