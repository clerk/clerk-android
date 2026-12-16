package com.clerk.ui.reverification

import com.clerk.api.session.SessionVerification
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class ReverificationPresenterTest {
  private val identity = SignedInIdentity(clientId = "client_1", sessionId = "sess_1")
  private val shown = mutableListOf<ReverificationRequest>()
  private var canShow = true
  private var current = identity
  private val presenter =
    ReverificationPresenter(
      display = { request -> canShow.also { if (it) shown += request } },
      launchScope = CoroutineScope(Dispatchers.Unconfined),
      currentIdentity = { current },
    )

  private fun TestScope.presentAsync(
    level: SessionVerification.Level = SessionVerification.Level.SECOND_FACTOR,
    identity: SignedInIdentity = this@ReverificationPresenterTest.identity,
  ) = async { presenter.present(level, identity) }.also { runCurrent() }

  @Test
  fun verifyingTheSignedInSessionReturnsVerified() = runTest {
    val caller = presentAsync()

    presenter.complete(shown.single(), verifiedSessionId = "sess_1")

    assertEquals(ReverificationOutcome.Verified(), caller.await())
    assertNull(presenter.request(shown.single().id))
  }

  @Test
  fun verifyingAnotherSessionReturnsCancelled() = runTest {
    val caller = presentAsync()

    presenter.complete(shown.single(), verifiedSessionId = "sess_2")

    assertEquals(ReverificationOutcome.Cancelled, caller.await())
  }

  @Test
  fun closingTheScreenReturnsCancelled() = runTest {
    val caller = presentAsync()

    presenter.dismiss(shown.single())

    assertEquals(ReverificationOutcome.Cancelled, caller.await())
  }

  @Test
  fun closingAfterVerifyingKeepsVerified() = runTest {
    val caller = presentAsync()

    presenter.complete(shown.single(), verifiedSessionId = "sess_1")
    presenter.dismiss(shown.single())

    assertEquals(ReverificationOutcome.Verified(), caller.await())
  }

  @Test
  fun aScreenThatCannotShowReturnsNotPresentedAndFreesTheSlot() = runTest {
    canShow = false
    assertEquals(ReverificationOutcome.NotPresented, presentAsync().await())

    canShow = true
    val retry = presentAsync()
    assertEquals(1, shown.size)
    presenter.dismiss(shown.single())
    retry.await()
  }

  @Test
  fun aScreenThatFailsToOpenReturnsNotPresentedAndFreesTheSlot() = runTest {
    val failing =
      ReverificationPresenter(
        display = { error("The system refused the launch.") },
        launchScope = CoroutineScope(Dispatchers.Unconfined),
      )

    val outcome = failing.present(SessionVerification.Level.SECOND_FACTOR, identity)

    assertEquals(ReverificationOutcome.NotPresented, outcome)
    assertEquals(
      ReverificationOutcome.NotPresented,
      failing.present(SessionVerification.Level.SECOND_FACTOR, identity),
    )
  }

  @Test
  fun callersAtTheSameLevelForTheSameIdentityShareOneScreen() = runTest {
    val first = presentAsync()
    val second = presentAsync()

    assertEquals(1, shown.size)
    val reset =
      ReverificationResult(
        ReverificationResult.PasswordReset("new-password", signOutOfOtherSessions = true)
      )
    presenter.complete(shown.single(), verifiedSessionId = "sess_1", result = reset)

    assertEquals(ReverificationOutcome.Verified(reset), first.await())
    assertEquals(ReverificationOutcome.Verified(reset), second.await())
  }

  @Test
  fun callersAtAnyLevelJoinAMultiFactorScreenForTheSameIdentity() = runTest {
    val multiFactor = presentAsync(SessionVerification.Level.MULTI_FACTOR)
    val secondFactor = presentAsync(SessionVerification.Level.SECOND_FACTOR)
    val firstFactor = presentAsync(SessionVerification.Level.FIRST_FACTOR)

    assertEquals(1, shown.size)
    presenter.complete(shown.single(), verifiedSessionId = "sess_1")

    assertEquals(ReverificationOutcome.Verified(), multiFactor.await())
    assertEquals(ReverificationOutcome.Verified(), secondFactor.await())
    assertEquals(ReverificationOutcome.Verified(), firstFactor.await())
  }

  @Test
  fun aCallerAtAnotherLevelWaitsForTheScreenThenShowsItsOwn() = runTest {
    val first = presentAsync(SessionVerification.Level.SECOND_FACTOR)
    val second = presentAsync(SessionVerification.Level.MULTI_FACTOR)
    assertEquals(1, shown.size)

    presenter.dismiss(shown[0])
    runCurrent()

    assertEquals(ReverificationOutcome.Cancelled, first.await())
    assertEquals(2, shown.size)
    assertEquals(SessionVerification.Level.MULTI_FACTOR, shown[1].level)
    presenter.complete(shown[1], verifiedSessionId = "sess_1")
    assertEquals(ReverificationOutcome.Verified(), second.await())
  }

  @Test
  fun aCallerWaitingForAnotherLevelCancelsWithoutAScreenWhenTheSessionChanges() = runTest {
    val first = presentAsync(SessionVerification.Level.FIRST_FACTOR)
    val second = presentAsync(SessionVerification.Level.MULTI_FACTOR)
    assertEquals(1, shown.size)

    current = identity.copy(sessionId = "sess_2")
    presenter.dismiss(shown[0])
    runCurrent()

    assertEquals(ReverificationOutcome.Cancelled, first.await())
    assertEquals(ReverificationOutcome.Cancelled, second.await())
    assertEquals(1, shown.size)
  }

  @Test
  fun aCallerForAnotherIdentityDoesNotJoinTheScreen() = runTest {
    presentAsync()
    current = identity.copy(sessionId = "sess_2")
    val other = presentAsync(identity = current)
    assertEquals(1, shown.size)

    presenter.dismiss(shown[0])
    runCurrent()

    assertEquals(2, shown.size)
    assertEquals("sess_2", shown[1].identity.sessionId)
    assertFalse(other.isCompleted)
    presenter.dismiss(shown[1])
    assertEquals(ReverificationOutcome.Cancelled, other.await())
  }

  @Test
  fun cancellingEveryCallerEndsTheScreenAsCancelled() = runTest {
    val caller = presentAsync()
    val request = shown.single()

    caller.cancel()
    runCurrent()

    assertTrue(request.isFinished)
    assertEquals(ReverificationOutcome.Cancelled, request.outcome.await())
    assertNull(presenter.request(request.id))
  }

  @Test
  fun cancellingOneOfTwoCallersKeepsTheScreenForTheOther() = runTest {
    val first = presentAsync()
    val second = presentAsync()
    val request = shown.single()

    first.cancel()
    runCurrent()

    assertFalse(request.isFinished)
    assertSame(request, presenter.request(request.id))
    presenter.complete(request, verifiedSessionId = "sess_1")
    assertEquals(ReverificationOutcome.Verified(), second.await())
  }

  @Test
  fun cancellingTheCallerWhileTheScreenOpensFreesTheSlot() = runTest {
    val opening = CompletableDeferred<Boolean>()
    val opened = mutableListOf<ReverificationRequest>()
    val slowPresenter =
      ReverificationPresenter(
        display = { request ->
          opened += request
          opening.await()
        },
        launchScope = CoroutineScope(Dispatchers.Unconfined),
      )
    val caller = async { slowPresenter.present(SessionVerification.Level.SECOND_FACTOR, identity) }
    runCurrent()
    val request = opened.single()

    caller.cancel()
    runCurrent()

    assertEquals(ReverificationOutcome.Cancelled, request.outcome.await())
    assertNull(slowPresenter.request(request.id))
    opening.complete(true)
    val next = async { slowPresenter.present(SessionVerification.Level.SECOND_FACTOR, identity) }
    runCurrent()
    assertEquals(2, opened.size)
    slowPresenter.dismiss(opened[1])
    assertEquals(ReverificationOutcome.Cancelled, next.await())
  }

  @Test
  fun cancellingTheCallerThatOpensTheScreenStillOpensItForAnotherCaller() = runTest {
    val opening = CompletableDeferred<Boolean>()
    val opened = mutableListOf<ReverificationRequest>()
    val slowPresenter =
      ReverificationPresenter(
        display = { request ->
          opening.await()
          opened += request
          true
        },
        launchScope = CoroutineScope(Dispatchers.Unconfined),
      )
    val first = async { slowPresenter.present(SessionVerification.Level.SECOND_FACTOR, identity) }
    runCurrent()
    val second = async { slowPresenter.present(SessionVerification.Level.SECOND_FACTOR, identity) }
    runCurrent()

    first.cancel()
    runCurrent()
    opening.complete(true)
    runCurrent()

    val request = opened.single()
    assertFalse(request.isFinished)
    slowPresenter.complete(request, verifiedSessionId = "sess_1")
    assertEquals(ReverificationOutcome.Verified(), second.await())
  }

  @Test
  fun aRequestWhoseOnlyCallerLeftBeforeTheLaunchNeverOpensTheScreen() = runTest {
    val launches = StandardTestDispatcher()
    val opened = mutableListOf<ReverificationRequest>()
    val queuedPresenter =
      ReverificationPresenter(
        display = { request -> true.also { opened += request } },
        launchScope = CoroutineScope(launches),
      )
    val caller = async {
      queuedPresenter.present(SessionVerification.Level.SECOND_FACTOR, identity)
    }
    runCurrent()

    caller.cancel()
    runCurrent()
    launches.scheduler.runCurrent()

    assertTrue(opened.isEmpty())
  }
}
