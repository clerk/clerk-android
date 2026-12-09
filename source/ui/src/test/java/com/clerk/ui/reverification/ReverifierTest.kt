package com.clerk.ui.reverification

import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.error.Error
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.session.ReverificationConfig
import com.clerk.api.session.ReverificationRequiredException
import com.clerk.api.session.SessionVerification
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ReverifierTest {
  private val signedIn = SignedInIdentity(clientId = "client_1", sessionId = "sess_1")
  private var identity = signedIn
  private val presented = mutableListOf<Pair<SessionVerification.Level, SignedInIdentity>>()
  private var outcome: ReverificationOutcome = ReverificationOutcome.Verified()
  private var duringPresent: () -> Unit = {}
  private var satisfied = false
  private var duringCheck: () -> Unit = {}

  private val reverifier =
    Reverifier(
      currentIdentity = { identity },
      present = { level, identity ->
        presented += level to identity
        duringPresent()
        outcome
      },
      isSatisfied = { _, _ ->
        duringCheck()
        satisfied
      },
    )

  private val apiReverificationRequired =
    ClerkResult.apiFailure(
      ClerkErrorResponse(errors = listOf(Error(code = "session_reverification_required")))
    )

  @Test
  fun aSuccessReturnsWithoutPresenting() = runTest {
    var runs = 0
    val result = reverifier.run { ClerkResult.success("done").also { runs++ } }

    assertEquals("done", (result as ClerkResult.Success).value)
    assertEquals(1, runs)
    assertTrue(presented.isEmpty())
  }

  @Test
  fun aFailureThatDoesNotAskForReverificationReturnsUnchanged() = runTest {
    val failure =
      ClerkResult.apiFailure(
        ClerkErrorResponse(errors = listOf(Error(code = "form_code_incorrect")))
      )

    val result = reverifier.run { failure }

    assertSame(failure, result)
    assertTrue(presented.isEmpty())
  }

  @Test
  fun aVerifiedPresentationRunsTheBlockOnceMore() = runTest {
    var runs = 0
    val result = reverifier.run {
      runs++
      if (runs == 1) apiReverificationRequired else ClerkResult.success("retried")
    }

    assertEquals("retried", (result as ClerkResult.Success).value)
    assertEquals(2, runs)
    assertEquals(listOf(SessionVerification.Level.SECOND_FACTOR to signedIn), presented)
  }

  @Test
  fun theBlockGetsNullFirstAndTheScreensResultOnTheRetry() = runTest {
    val reset = ReverificationResult(ReverificationResult.PasswordReset("new-password", false))
    outcome = ReverificationOutcome.Verified(reset)
    val received = mutableListOf<ReverificationResult?>()

    val result = reverifier.run { reverification ->
      received += reverification
      if (received.size == 1) apiReverificationRequired else ClerkResult.success("retried")
    }

    assertEquals("retried", (result as ClerkResult.Success).value)
    assertEquals(listOf(null, reset), received)
  }

  @Test
  fun aBlockThatSucceedsFirstGetsNull() = runTest {
    val received = mutableListOf<ReverificationResult?>()

    reverifier.run { reverification ->
      received += reverification
      ClerkResult.success("done")
    }

    assertEquals(listOf<ReverificationResult?>(null), received)
    assertTrue(presented.isEmpty())
  }

  @Test
  fun theRetryRunsOnlyOnceEvenWhenItAsksForReverificationAgain() = runTest {
    var runs = 0
    val result = reverifier.run { apiReverificationRequired.also { runs++ } }

    assertSame(apiReverificationRequired, result)
    assertEquals(2, runs)
    assertEquals(1, presented.size)
  }

  @Test
  fun aClosedScreenReturnsACancelledFailureWithoutRetrying() = runTest {
    outcome = ReverificationOutcome.Cancelled
    var runs = 0

    val result = reverifier.run { apiReverificationRequired.also { runs++ } }

    assertTrue((result as ClerkResult.Failure).throwable is ReverificationCancellationException)
    assertEquals(1, runs)
  }

  @Test
  fun aScreenThatCannotShowReturnsTheOriginalFailure() = runTest {
    outcome = ReverificationOutcome.NotPresented
    var runs = 0

    val result = reverifier.run { apiReverificationRequired.also { runs++ } }

    assertSame(apiReverificationRequired, result)
    assertEquals(1, runs)
  }

  @Test
  fun noSignedInSessionFailsWithoutPresenting() = runTest {
    identity = SignedInIdentity(clientId = "client_1", sessionId = null)

    val result = reverifier.run { apiReverificationRequired }

    assertTrue((result as ClerkResult.Failure).throwable is IllegalStateException)
    assertTrue(presented.isEmpty())
  }

  @Test
  fun aSessionChangeWhileTheScreenShowsCancelsWithoutRetrying() = runTest {
    duringPresent = { identity = signedIn.copy(sessionId = "sess_2") }
    var runs = 0

    val result = reverifier.run { apiReverificationRequired.also { runs++ } }

    assertTrue((result as ClerkResult.Failure).throwable is ReverificationCancellationException)
    assertEquals(1, runs)
  }

  @Test
  fun aSessionChangeDuringTheFirstRunCancelsWithoutPresenting() = runTest {
    val result = reverifier.run {
      identity = signedIn.copy(clientId = "client_2")
      apiReverificationRequired
    }

    assertTrue((result as ClerkResult.Failure).throwable is ReverificationCancellationException)
    assertTrue(presented.isEmpty())
  }

  @Test
  fun anAppReportedExceptionPresentsAtTheLevelItAsksFor() = runTest {
    var runs = 0
    reverifier.run {
      runs++
      if (runs == 1) {
        ClerkResult.unknownFailure(ReverificationRequiredException(ReverificationConfig.StrictMfa))
      } else {
        ClerkResult.success(Unit)
      }
    }

    assertEquals(SessionVerification.Level.MULTI_FACTOR, presented.single().first)
  }

  @Test
  fun anAppReportedUnsupportedRequirementFailsWithoutPresentingOrRetrying() = runTest {
    var runs = 0

    val result = reverifier.run {
      runs++
      ClerkResult.unknownFailure(
        ReverificationRequiredException(
          ReverificationConfig.Custom(SessionVerification.Level.MULTI_FACTOR, 0)
        )
      )
    }

    assertTrue((result as ClerkResult.Failure).throwable is IllegalArgumentException)
    assertEquals(1, runs)
    assertTrue(presented.isEmpty())
  }

  @Test
  fun eachRequirementMapsToTheLevelItVerifies() {
    val levels =
      listOf(
          null,
          ReverificationConfig.StrictMfa,
          ReverificationConfig.Strict,
          ReverificationConfig.Moderate,
          ReverificationConfig.Lax,
          ReverificationConfig.Custom(SessionVerification.Level.FIRST_FACTOR, 5),
          ReverificationConfig.Custom(SessionVerification.Level.UNKNOWN, 5),
          ReverificationConfig.Custom(SessionVerification.Level.FIRST_FACTOR, 0),
        )
        .map { ReverificationRequiredException(it).levelOrNull }

    assertEquals(
      listOf(
        SessionVerification.Level.SECOND_FACTOR,
        SessionVerification.Level.MULTI_FACTOR,
        SessionVerification.Level.SECOND_FACTOR,
        SessionVerification.Level.SECOND_FACTOR,
        SessionVerification.Level.SECOND_FACTOR,
        SessionVerification.Level.FIRST_FACTOR,
        null,
        null,
      ),
      levels,
    )
  }

  @Test
  fun aSatisfiedRequirementSucceedsWithoutPresenting() = runTest {
    satisfied = true

    val result = reverifier.verify(ReverificationConfig.Strict)

    assertEquals(ReverificationResult(), (result as ClerkResult.Success).value)
    assertTrue(presented.isEmpty())
  }

  @Test
  fun aRequirementSatisfiedForASessionThatIsNoLongerActiveIsCancelled() = runTest {
    satisfied = true
    duringCheck = { identity = signedIn.copy(sessionId = "sess_2") }

    val result = reverifier.verify(ReverificationConfig.Strict)

    assertTrue((result as ClerkResult.Failure).throwable is ReverificationCancellationException)
    assertTrue(presented.isEmpty())
  }

  @Test
  fun anUnsatisfiedRequirementPresentsAtItsLevel() = runTest {
    val result = reverifier.verify(ReverificationConfig.StrictMfa)

    assertTrue(result is ClerkResult.Success)
    assertEquals(listOf(SessionVerification.Level.MULTI_FACTOR to signedIn), presented)
  }

  @Test
  fun anUnsatisfiedRequirementReturnsWhatHappenedOnTheScreen() = runTest {
    val reset = ReverificationResult(ReverificationResult.PasswordReset("new-password", true))
    outcome = ReverificationOutcome.Verified(reset)

    val result = reverifier.verify(ReverificationConfig.Strict)

    assertEquals(reset, (result as ClerkResult.Success).value)
  }

  @Test
  fun aRequirementClosedOnTheScreenIsCancelled() = runTest {
    outcome = ReverificationOutcome.Cancelled

    val result = reverifier.verify(ReverificationConfig.Lax)

    assertTrue((result as ClerkResult.Failure).throwable is ReverificationCancellationException)
  }

  @Test
  fun aRequirementVerifiedForASessionThatIsNoLongerActiveIsCancelled() = runTest {
    duringPresent = { identity = signedIn.copy(sessionId = "sess_2") }

    val result = reverifier.verify(ReverificationConfig.Strict)

    assertTrue((result as ClerkResult.Failure).throwable is ReverificationCancellationException)
  }

  @Test
  fun aRequirementThatCannotShowFails() = runTest {
    outcome = ReverificationOutcome.NotPresented

    val result = reverifier.verify(ReverificationConfig.Strict)

    assertTrue((result as ClerkResult.Failure).throwable is IllegalStateException)
  }

  @Test
  fun aRequirementWithNoSessionFailsWithoutPresenting() = runTest {
    identity = SignedInIdentity(clientId = "client_1", sessionId = null)

    val result = reverifier.verify(ReverificationConfig.Strict)

    assertTrue((result as ClerkResult.Failure).throwable is IllegalStateException)
    assertTrue(presented.isEmpty())
  }

  @Test
  fun anUnsupportedCustomRequirementFailsWithoutPresenting() = runTest {
    val results =
      listOf(
          ReverificationConfig.Custom(SessionVerification.Level.UNKNOWN, 10),
          ReverificationConfig.Custom(SessionVerification.Level.FIRST_FACTOR, 0),
        )
        .map { reverifier.verify(it) }

    results.forEach {
      assertTrue((it as ClerkResult.Failure).throwable is IllegalArgumentException)
    }
    assertTrue(presented.isEmpty())
  }
}
