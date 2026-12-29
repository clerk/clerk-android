package com.clerk.api.network.serialization

import com.clerk.api.magiclink.NativeMagicLinkError
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.error.Error
import java.io.IOException
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class ClerkResultGetOrThrowTest {
  @Test
  fun `getOrThrow returns the success value`() {
    val result: ClerkResult<String, ClerkErrorResponse> = ClerkResult.success("value")

    assertEquals("value", result.getOrThrow())
  }

  @Test
  fun `getOrThrow keeps the API error and HTTP status`() {
    val error = errorResponse(message = "Incorrect", longMessage = "Password is incorrect.")
    val failure = ClerkResult.httpFailure(code = 422, error = error)

    val exception = thrownBy(failure)

    assertSame(failure, exception.failure)
    assertSame(error, exception.error)
    assertEquals(422, exception.code)
    assertEquals(ClerkResult.Failure.ErrorType.HTTP, exception.errorType)
    assertEquals("Password is incorrect.", exception.message)
    assertNull(exception.cause)
  }

  @Test
  fun `getOrThrow uses the short message when there is no long message`() {
    val failure = ClerkResult.apiFailure(errorResponse(message = "Incorrect", longMessage = null))

    assertEquals("Incorrect", thrownBy(failure).message)
  }

  @Test
  fun `getOrThrow keeps the original throwable as the cause`() {
    val throwable = IOException("offline")

    val exception = thrownBy(ClerkResult.unknownFailure(throwable))

    assertSame(throwable, exception.cause)
    assertEquals("offline", exception.message)
    assertEquals(ClerkResult.Failure.ErrorType.UNKNOWN, exception.errorType)
    assertNull(exception.error)
    assertNull(exception.code)
  }

  @Test
  fun `getOrThrow keeps errors that are not a ClerkErrorResponse on the failure`() {
    val error = NativeMagicLinkError("approval_token_expired", "The link expired.")

    val exception = thrownBy(ClerkResult.apiFailure(error))

    assertNull(exception.error)
    assertSame(error, exception.failure.error)
    assertEquals("The link expired.", exception.message)
  }

  @Test
  fun `getOrThrow uses the magic link reason code when there is no message`() {
    val failure = ClerkResult.apiFailure(NativeMagicLinkError("approval_token_expired"))

    assertEquals("approval_token_expired", thrownBy(failure).message)
  }

  @Test
  fun `getOrThrow describes failures that have no message`() {
    val http = ClerkResult.httpFailure<ClerkErrorResponse>(code = 500)
    val emptyErrors = ClerkResult.apiFailure(ClerkErrorResponse(errors = emptyList()))

    assertEquals("Clerk call failed: HTTP 500", thrownBy(http).message)
    assertEquals("Clerk call failed: API", thrownBy(emptyErrors).message)
  }

  @Test
  fun `getOrThrow wraps a reported cancellation so it does not cancel the caller`() {
    val cancellation = CancellationException("cancelled")

    val exception = thrownBy(ClerkResult.unknownFailure(cancellation))

    assertSame(cancellation, exception.cause)
  }

  private fun thrownBy(failure: ClerkResult.Failure<*>): ClerkException {
    val result: ClerkResult<String, Any> = failure
    return assertThrows(ClerkException::class.java) { result.getOrThrow() }
  }

  private fun errorResponse(message: String, longMessage: String?) =
    ClerkErrorResponse(
      errors = listOf(Error(message = message, longMessage = longMessage, code = "some_code"))
    )
}
