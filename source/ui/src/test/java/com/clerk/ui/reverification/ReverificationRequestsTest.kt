package com.clerk.ui.reverification

import com.clerk.api.session.SessionVerification
import com.clerk.api.session.sendEmailCode
import com.clerk.api.session.sendPhoneCode
import com.clerk.api.session.verifyWithEmailCode
import com.clerk.api.session.verifyWithPasskey
import com.clerk.api.session.verifyWithPassword
import com.clerk.api.session.verifyWithResetPasswordEmailCode
import com.clerk.ui.auth.VerificationUiState
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReverificationRequestsTest : ReverificationViewModelTestBase() {
  @Test
  fun aRequestThatEndsLateLeavesANewerScreenLoading() = runTest {
    prefersPassword = true
    val passwordCheck = CompletableDeferred<Unit>()
    val passkeyPrompt = CompletableDeferred<Unit>()
    val viewModel = startedViewModel()
    coEvery { session.verifyWithPassword(any()) } coAnswers
      {
        passwordCheck.await()
        failure("form_password_incorrect")
      }
    coEvery { session.verifyWithPasskey(any()) } coAnswers
      {
        passkeyPrompt.await()
        failure("passkey_cancelled")
      }
    advanceUntilIdle()
    viewModel.screen().verifyPassword()
    advanceUntilIdle()
    viewModel.navigate(firstFactor(passkey))
    val passkeyScreen = viewModel.screen()
    passkeyScreen.verifyWithCredential()
    advanceUntilIdle()

    passwordCheck.complete(Unit)
    advanceUntilIdle()

    assertTrue(passkeyScreen.state.value.isLoading)
    passkeyPrompt.complete(Unit)
    advanceUntilIdle()
    assertFalse(passkeyScreen.state.value.isLoading)
  }

  @Test
  fun aPasswordErrorForTextTheUserHasSinceChangedIsDropped() = runTest {
    prefersPassword = true
    val passwordCheck = CompletableDeferred<Unit>()
    val viewModel = startedViewModel()
    coEvery { session.verifyWithPassword(any()) } coAnswers
      {
        passwordCheck.await()
        failure("form_password_incorrect")
      }
    advanceUntilIdle()
    val passwordScreen = viewModel.screen()
    passwordScreen.updateInput("wrong horse")
    passwordScreen.verifyPassword()
    advanceUntilIdle()

    passwordScreen.updateInput("correct horse")
    passwordCheck.complete(Unit)
    advanceUntilIdle()

    assertNull(passwordScreen.state.value.fieldError)
    assertFalse(passwordScreen.state.value.isLoading)
  }

  @Test
  fun aScreenStaysBusyWithItsCheckWhenTheUserComesBackToIt() = runTest {
    prefersPassword = true
    val passwordCheck = CompletableDeferred<Unit>()
    val viewModel = startedViewModel()
    coEvery { session.verifyWithPassword(any()) } coAnswers
      {
        passwordCheck.await()
        failure("form_password_incorrect")
      }
    advanceUntilIdle()
    viewModel.screen().verifyPassword()
    advanceUntilIdle()
    viewModel.navigate(otherMethods(password))
    viewModel.pop()

    assertTrue(viewModel.screen().state.value.isLoading)
    viewModel.screen().verifyPassword()
    passwordCheck.complete(Unit)
    advanceUntilIdle()

    coVerify(exactly = 1) { session.verifyWithPassword(any()) }
    assertFalse(viewModel.screen().state.value.isLoading)
    assertEquals("form_password_incorrect", viewModel.screen().state.value.fieldError)
  }

  @Test
  fun aPoppedScreensLateFailureDoesNotReachTheScreenThatReplacedIt() = runTest {
    val emailCheck = CompletableDeferred<Unit>()
    var calls = 0
    val viewModel = startedViewModel()
    coEvery { session.verifyWithEmailCode(any()) } coAnswers
      {
        if (calls++ == 0) emailCheck.await()
        failure("too_many_requests")
      }
    advanceUntilIdle()
    viewModel.navigate(otherMethods(email))
    viewModel.navigate(firstFactor(email))
    viewModel.screen().verifyCode("111111")
    advanceUntilIdle()
    viewModel.pop()
    viewModel.navigate(firstFactor(email))
    val replacement = viewModel.screen()

    emailCheck.complete(Unit)
    advanceUntilIdle()

    assertEquals(VerificationUiState.Idle, replacement.state.value.codeState)
    assertNull(viewModel.state.value.errorMessage)
  }

  @Test
  fun aPoppedScreensLateSuccessStillMovesTheFlowOn() = runTest {
    val passwordCheck = CompletableDeferred<Unit>()
    val viewModel = startedViewModel()
    coEvery { session.verifyWithPassword(any()) } coAnswers
      {
        passwordCheck.await()
        needsSecondFactor
      }
    advanceUntilIdle()
    viewModel.navigate(otherMethods(email))
    viewModel.navigate(firstFactor(password))
    viewModel.screen().verifyPassword()
    advanceUntilIdle()
    viewModel.pop()

    passwordCheck.complete(Unit)
    advanceUntilIdle()

    assertEquals(
      listOf(ReverificationDestination.FactorEntry(totp, SECOND)),
      viewModel.destinations,
    )
  }

  @Test
  fun aFreshCodeIsCheckedWhileAnOlderCheckIsStillPending() = runTest {
    val oldCheck = CompletableDeferred<Unit>()
    val newCheck = CompletableDeferred<Unit>()
    val viewModel =
      startedViewModel(
        verification(SessionVerification.Status.NEEDS_FIRST_FACTOR, listOf(email, phone))
      )
    coEvery { session.sendEmailCode(any()) } returns sent
    coEvery { session.sendPhoneCode(any()) } returns sent
    coEvery { session.verifyWithEmailCode("111111") } coAnswers
      {
        oldCheck.await()
        failure("form_code_incorrect")
      }
    coEvery { session.verifyWithEmailCode("424242") } coAnswers
      {
        newCheck.await()
        needsSecondFactor
      }
    advanceUntilIdle()
    val emailScreen = viewModel.screen()
    emailScreen.sendCodeIfNeeded()
    emailScreen.verifyCode("111111")
    advanceUntilIdle()
    viewModel.navigate(otherMethods(email))
    viewModel.navigate(firstFactor(phone))
    viewModel.screen().sendCodeIfNeeded()
    advanceUntilIdle()
    viewModel.pop()
    viewModel.pop()

    emailScreen.sendCodeIfNeeded()
    advanceUntilIdle()
    assertEquals(VerificationUiState.Idle, emailScreen.state.value.codeState)
    emailScreen.verifyCode("424242")
    oldCheck.complete(Unit)
    advanceUntilIdle()

    coVerify(exactly = 2) { session.sendEmailCode(any()) }
    assertEquals(VerificationUiState.Verifying, emailScreen.state.value.codeState)
    newCheck.complete(Unit)
    advanceUntilIdle()
    assertEquals(VerificationUiState.Verified, emailScreen.state.value.codeState)
  }

  @Test
  fun aRejectedNewPasswordReachesItsFormAfterTheUserGoesBack() = runTest {
    val resetCheck = CompletableDeferred<Unit>()
    val viewModel = startedViewModel()
    coEvery { session.verifyWithResetPasswordEmailCode(any(), any(), any()) } coAnswers
      {
        resetCheck.await()
        failure("form_password_length_too_short", paramName = "password")
      }
    advanceUntilIdle()
    val newPassword = ReverificationDestination.NewPassword(resetEmail, PasswordResetReason.PWNED)
    viewModel.navigate(newPassword)
    viewModel.updateNewPassword("short")
    viewModel.navigate(firstFactor(resetEmail))
    viewModel.screen().verifyCode("424242")
    advanceUntilIdle()
    viewModel.pop()

    resetCheck.complete(Unit)
    advanceUntilIdle()

    assertEquals(newPassword, viewModel.top)
    assertEquals("form_password_length_too_short", viewModel.state.value.newPassword.error)
  }

  @Test
  fun aRejectionOfAPasswordTheUserHasSinceChangedIsDropped() = runTest {
    val resetCheck = CompletableDeferred<Unit>()
    val viewModel = startedViewModel()
    coEvery { session.verifyWithResetPasswordEmailCode(any(), any(), any()) } coAnswers
      {
        resetCheck.await()
        failure("form_password_length_too_short", paramName = "password")
      }
    advanceUntilIdle()
    viewModel.navigate(ReverificationDestination.NewPassword(resetEmail, PasswordResetReason.PWNED))
    viewModel.updateNewPassword("short")
    viewModel.navigate(firstFactor(resetEmail))
    viewModel.screen().verifyCode("424242")
    advanceUntilIdle()
    viewModel.pop()
    viewModel.updateNewPassword("Much-Longer-Evidence-0000")

    resetCheck.complete(Unit)
    advanceUntilIdle()

    assertNull(viewModel.state.value.newPassword.error)
  }

  @Test
  fun aCodeFailureShowsItsErrorOnItsOwnScreen() = runTest {
    val viewModel = startedViewModel()
    coEvery { session.verifyWithEmailCode(any()) } returns failure("too_many_requests")
    advanceUntilIdle()

    viewModel.screen().verifyCode("111111")
    advanceUntilIdle()

    assertEquals("too_many_requests", viewModel.state.value.errorMessage)
  }

  @Test
  fun aLateCodeFailureDoesNotShowItsErrorOverALaterScreen() = runTest {
    val emailCheck = CompletableDeferred<Unit>()
    val viewModel = startedViewModel()
    coEvery { session.verifyWithEmailCode(any()) } coAnswers
      {
        emailCheck.await()
        failure("too_many_requests")
      }
    advanceUntilIdle()
    viewModel.screen().verifyCode("111111")
    advanceUntilIdle()
    viewModel.navigate(otherMethods(email))
    viewModel.navigate(firstFactor(password))

    emailCheck.complete(Unit)
    advanceUntilIdle()

    assertNull(viewModel.state.value.errorMessage)
  }

  @Test
  fun aSecondSuccessForTheSameStageLeavesItsStepsAlone() = runTest {
    val checks = listOf(CompletableDeferred<Unit>(), CompletableDeferred<Unit>())
    val viewModel = startedViewModel()
    coEvery { session.verifyWithEmailCode(any()) } coAnswers
      {
        checks[0].await()
        needsSecondFactor
      }
    coEvery { session.verifyWithPassword(any()) } coAnswers
      {
        checks[1].await()
        needsSecondFactor
      }
    advanceUntilIdle()
    viewModel.screen().verifyCode("424242")
    advanceUntilIdle()
    viewModel.navigate(otherMethods(email))
    viewModel.navigate(firstFactor(password))
    viewModel.screen().verifyPassword()
    advanceUntilIdle()

    checks[1].complete(Unit)
    advanceUntilIdle()
    viewModel.clearPoppedScreens()
    val totpEntry = ReverificationDestination.FactorEntry(totp, SECOND)
    assertEquals(listOf(totpEntry), viewModel.destinations)
    viewModel.navigate(otherMethods(totp, SECOND))

    checks[0].complete(Unit)
    advanceUntilIdle()

    assertEquals(listOf(totpEntry, otherMethods(totp, SECOND)), viewModel.destinations)
  }

  @Test
  fun anIncorrectCodeMarksTheCodeIncorrect() = runTest {
    val viewModel = startedViewModel()
    coEvery { session.verifyWithEmailCode(any()) } returns failure("form_code_incorrect")
    advanceUntilIdle()
    val emailScreen = viewModel.screen()

    emailScreen.verifyCode("111111")
    advanceUntilIdle()

    assertEquals(VerificationUiState.IncorrectCode, emailScreen.state.value.codeState)
  }

  @Test
  fun aCodeCorrectedDuringAnIncorrectCheckIsCheckedNext() = runTest {
    val firstCheck = CompletableDeferred<Unit>()
    val viewModel = startedViewModel()
    coEvery { session.verifyWithEmailCode("111111") } coAnswers
      {
        firstCheck.await()
        failure("form_code_incorrect")
      }
    coEvery { session.verifyWithEmailCode("424242") } returns needsSecondFactor
    advanceUntilIdle()
    val emailScreen = viewModel.screen()

    emailScreen.updateCode("111111")
    advanceUntilIdle()
    emailScreen.updateCode("424242")
    firstCheck.complete(Unit)
    advanceUntilIdle()

    coVerify(exactly = 1) { session.verifyWithEmailCode("424242") }
    assertEquals(VerificationUiState.Verified, emailScreen.state.value.codeState)
  }

  @Test
  fun aCodeEditedDuringASuccessfulCheckIsNotSent() = runTest {
    val firstCheck = CompletableDeferred<Unit>()
    val viewModel = startedViewModel()
    coEvery { session.verifyWithEmailCode("424242") } coAnswers
      {
        firstCheck.await()
        needsSecondFactor
      }
    advanceUntilIdle()
    val emailScreen = viewModel.screen()

    emailScreen.updateCode("424242")
    advanceUntilIdle()
    emailScreen.updateCode("111111")
    firstCheck.complete(Unit)
    advanceUntilIdle()

    coVerify(exactly = 0) { session.verifyWithEmailCode("111111") }
    assertEquals(VerificationUiState.Verified, emailScreen.state.value.codeState)
  }

  @Test
  fun aCodeShortenedDuringAnIncorrectCheckIsNotSent() = runTest {
    val firstCheck = CompletableDeferred<Unit>()
    val viewModel = startedViewModel()
    coEvery { session.verifyWithEmailCode(any()) } coAnswers
      {
        firstCheck.await()
        failure("form_code_incorrect")
      }
    advanceUntilIdle()
    val emailScreen = viewModel.screen()

    emailScreen.updateCode("111111")
    advanceUntilIdle()
    emailScreen.updateCode("424242")
    emailScreen.updateCode("42424")
    firstCheck.complete(Unit)
    advanceUntilIdle()

    coVerify(exactly = 1) { session.verifyWithEmailCode(any()) }
    assertEquals(VerificationUiState.IncorrectCode, emailScreen.state.value.codeState)
  }

  @Test
  fun aCodeIsSentOncePerFactorUntilTheUserAsksAgain() = runTest {
    val viewModel = startedViewModel()
    coEvery { session.sendEmailCode(any()) } returns sent
    advanceUntilIdle()
    val emailScreen = viewModel.screen()

    emailScreen.sendCodeIfNeeded()
    advanceUntilIdle()
    emailScreen.sendCodeIfNeeded()
    advanceUntilIdle()
    coVerify(exactly = 1) { session.sendEmailCode("idn_email") }

    emailScreen.resendCode()
    advanceUntilIdle()
    coVerify(exactly = 2) { session.sendEmailCode("idn_email") }
  }

  @Test
  fun aCodeScreenOpenedAgainDoesNotSendAnotherCode() = runTest {
    val viewModel = startedViewModel()
    coEvery { session.sendEmailCode(any()) } returns sent
    advanceUntilIdle()
    viewModel.screen().sendCodeIfNeeded()
    advanceUntilIdle()

    viewModel.navigate(otherMethods(email))
    viewModel.navigate(firstFactor(email))
    viewModel.screen().sendCodeIfNeeded()
    advanceUntilIdle()

    coVerify(exactly = 1) { session.sendEmailCode("idn_email") }
  }

  @Test
  fun aCodeThatFailsToSendShowsTheErrorUntilCleared() = runTest {
    val viewModel = startedViewModel()
    coEvery { session.sendEmailCode(any()) } returns failure("too_many_requests")
    advanceUntilIdle()

    viewModel.sendCodeIfNeeded(email, FIRST, viewModel.topEntryId)
    advanceUntilIdle()
    assertEquals("too_many_requests", viewModel.state.value.errorMessage)

    viewModel.clearError()
    assertNull(viewModel.state.value.errorMessage)
  }

  @Test
  fun aCodeThatFailsToSendAfterTheUserMovedOnShowsNoError() = runTest {
    val emailSend = CompletableDeferred<Unit>()
    val viewModel = startedViewModel()
    coEvery { session.sendEmailCode(any()) } coAnswers
      {
        emailSend.await()
        failure("too_many_requests")
      }
    advanceUntilIdle()
    viewModel.screen().sendCodeIfNeeded()
    advanceUntilIdle()
    viewModel.navigate(otherMethods(email))
    viewModel.navigate(firstFactor(password))

    emailSend.complete(Unit)
    advanceUntilIdle()

    assertNull(viewModel.state.value.errorMessage)
  }

  @Test
  fun enteringTheCodeScreenAgainWhileACodeIsSendingDoesNotSendAnother() = runTest {
    val viewModel = startedViewModel()
    coEvery { session.sendEmailCode(any()) } returns sent
    advanceUntilIdle()

    viewModel.sendCodeIfNeeded(email, FIRST, viewModel.topEntryId)
    viewModel.sendCodeIfNeeded(email, FIRST, viewModel.topEntryId)
    advanceUntilIdle()

    coVerify(exactly = 1) { session.sendEmailCode("idn_email") }
  }

  @Test
  fun aCodeThatFailedToSendIsSentAgainOnTheNextVisit() = runTest {
    val viewModel = startedViewModel()
    coEvery { session.sendEmailCode(any()) } returns failure("too_many_requests")
    advanceUntilIdle()

    viewModel.sendCodeIfNeeded(email, FIRST, viewModel.topEntryId)
    advanceUntilIdle()
    viewModel.sendCodeIfNeeded(email, FIRST, viewModel.topEntryId)
    advanceUntilIdle()

    coVerify(exactly = 2) { session.sendEmailCode("idn_email") }
  }

  private fun holdFirstEmailCode(): CompletableDeferred<Unit> {
    val release = CompletableDeferred<Unit>()
    var calls = 0
    coEvery { session.sendEmailCode(any()) } coAnswers
      {
        if (calls++ == 0) release.await()
        sent
      }
    return release
  }

  @Test
  fun onlyTheLatestCodeQueuedBehindAPendingSendIsSent() = runTest {
    val viewModel = startedViewModel()
    val emailHeld = holdFirstEmailCode()
    coEvery { session.sendPhoneCode(any()) } returns sent
    advanceUntilIdle()

    viewModel.sendCodeIfNeeded(email, FIRST, viewModel.topEntryId)
    advanceUntilIdle()
    repeat(3) {
      viewModel.sendCodeIfNeeded(phone, FIRST, viewModel.topEntryId)
      advanceUntilIdle()
      viewModel.sendCodeIfNeeded(email, FIRST, viewModel.topEntryId)
      advanceUntilIdle()
    }
    emailHeld.complete(Unit)
    advanceUntilIdle()

    coVerify(exactly = 0) { session.sendPhoneCode(any()) }
    coVerify(exactly = 2) { session.sendEmailCode("idn_email") }
    viewModel.sendCodeIfNeeded(email, FIRST, viewModel.topEntryId)
    advanceUntilIdle()
    coVerify(exactly = 2) { session.sendEmailCode("idn_email") }
  }

  @Test
  fun aPendingPasskeyPromptDoesNotHoldBackACode() = runTest {
    val passkeyPrompt = CompletableDeferred<Unit>()
    val viewModel = startedViewModel()
    coEvery { session.verifyWithPasskey(any()) } coAnswers
      {
        passkeyPrompt.await()
        failure("passkey_cancelled")
      }
    coEvery { session.sendPhoneCode(any()) } returns sent
    advanceUntilIdle()
    viewModel.navigate(firstFactor(passkey))

    viewModel.screen().verifyWithCredential()
    advanceUntilIdle()
    viewModel.sendCodeIfNeeded(phone, FIRST, viewModel.topEntryId)
    advanceUntilIdle()

    coVerify(exactly = 1) { session.sendPhoneCode("idn_phone") }
    passkeyPrompt.complete(Unit)
    advanceUntilIdle()
  }

  @Test
  fun aPasskeyAttemptMakesTheCodeScreenSendANewCode() = runTest {
    val viewModel = startedViewModel()
    val emailHeld = holdFirstEmailCode()
    coEvery { session.verifyWithPasskey(any()) } returns failure("passkey_cancelled")
    advanceUntilIdle()
    viewModel.sendCodeIfNeeded(email, FIRST, viewModel.topEntryId)
    advanceUntilIdle()
    viewModel.navigate(firstFactor(passkey))

    viewModel.screen().verifyWithCredential()
    emailHeld.complete(Unit)
    advanceUntilIdle()
    viewModel.sendCodeIfNeeded(email, FIRST, viewModel.topEntryId)
    advanceUntilIdle()

    coVerifyOrder {
      session.sendEmailCode("idn_email")
      session.verifyWithPasskey(any())
      session.sendEmailCode("idn_email")
    }
  }

  @Test
  fun aPasskeyScreenTriesOnItsOwnOnlyOnce() = runTest {
    val viewModel = startedViewModel()
    coEvery { session.verifyWithPasskey(any()) } returns failure("passkey_cancelled")
    advanceUntilIdle()
    viewModel.navigate(firstFactor(passkey))
    val passkeyScreen = viewModel.screen()

    passkeyScreen.attemptAutomatically()
    advanceUntilIdle()
    passkeyScreen.attemptAutomatically()
    advanceUntilIdle()

    coVerify(exactly = 1) { session.verifyWithPasskey(any()) }
  }
}
