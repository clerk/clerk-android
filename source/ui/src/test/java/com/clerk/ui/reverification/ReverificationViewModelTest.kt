package com.clerk.ui.reverification

import com.clerk.api.auth.types.Strategy
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.error.Error
import com.clerk.api.network.model.factor.Factor
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.session.Session
import com.clerk.api.session.SessionVerification
import com.clerk.api.session.fetchToken
import com.clerk.api.session.sendEmailCode
import com.clerk.api.session.sendPhoneCode
import com.clerk.api.session.startVerification
import com.clerk.api.session.verifyWithEmailCode
import com.clerk.api.session.verifyWithPasskey
import com.clerk.api.session.verifyWithPassword
import com.clerk.api.session.verifyWithResetPasswordEmailCode
import com.clerk.ui.auth.VerificationUiState
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReverificationViewModelTest {
  private val dispatcher = StandardTestDispatcher()
  private val session = mockk<Session>(relaxed = true) { every { id } returns "sess_1" }
  private val password = Factor(strategy = Strategy.Password.value)
  private val email =
    Factor(
      strategy = Strategy.EmailCode.value,
      safeIdentifier = "sam+clerk_test@clerk.dev",
      emailAddressId = "idn_email",
    )
  private val resetEmail =
    Factor(strategy = Strategy.ResetPasswordEmailCode.value, emailAddressId = "idn_email")
  private val totp = Factor(strategy = Strategy.Totp.value)
  private var prefersPassword = false

  @Before
  fun setUp() {
    Dispatchers.setMain(dispatcher)
    mockkStatic(
      "com.clerk.api.session.SessionVerificationExtensionsKt",
      "com.clerk.api.session.SessionVerificationConvenienceExtensionsKt",
      "com.clerk.api.session.SessionKt",
    )
    coEvery { session.fetchToken(any()) } returns ClerkResult.success(mockk(relaxed = true))
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
    unmockkAll()
  }

  private fun verification(
    status: SessionVerification.Status,
    firstFactors: List<Factor> = listOf(email, password, resetEmail),
    secondFactors: List<Factor> = listOf(totp),
  ) =
    SessionVerification(
      id = "sv_1",
      status = status,
      supportedFirstFactors = firstFactors,
      supportedSecondFactors = secondFactors,
    )

  private fun failure(code: String, paramName: String? = null) =
    ClerkResult.apiFailure(
      ClerkErrorResponse(
        errors =
          listOf(
            Error(
              message = code,
              longMessage = code,
              code = code,
              meta = paramName?.let { buildJsonObject { put("param_name", it) } },
            )
          )
      )
    )

  private fun startedViewModel(
    start: SessionVerification = verification(SessionVerification.Status.NEEDS_FIRST_FACTOR)
  ): ReverificationViewModel {
    coEvery { session.startVerification(any()) } returns ClerkResult.success(start)
    return ReverificationViewModel(
      level = SessionVerification.Level.SECOND_FACTOR,
      sessionId = "sess_1",
      currentSession = { session },
      prefersPassword = { prefersPassword },
      hasLocalBiometricCredential = { false },
      ioDispatcher = dispatcher,
    )
  }

  private val ReverificationViewModel.top: ReverificationDestination?
    get() = state.value.backStack.lastOrNull()

  @Test
  fun needingAFirstFactorShowsTheStartingFactor() = runTest {
    val viewModel = startedViewModel()
    advanceUntilIdle()

    assertEquals(ReverificationPhase.Ready, viewModel.state.value.phase)
    assertEquals(
      listOf(ReverificationDestination.FactorEntry(email, ReverificationStage.FIRST_FACTOR)),
      viewModel.state.value.backStack,
    )
  }

  @Test
  fun anInstanceThatPrefersPasswordStartsOnPassword() = runTest {
    prefersPassword = true
    val viewModel = startedViewModel()
    advanceUntilIdle()

    assertEquals(
      ReverificationDestination.FactorEntry(password, ReverificationStage.FIRST_FACTOR),
      viewModel.top,
    )
  }

  @Test
  fun needingASecondFactorReplacesTheFirstFactorSteps() = runTest {
    prefersPassword = true
    val viewModel = startedViewModel()
    coEvery { session.verifyWithPassword(any()) } returns
      ClerkResult.success(verification(SessionVerification.Status.NEEDS_SECOND_FACTOR))
    advanceUntilIdle()
    viewModel.navigate(
      ReverificationDestination.AlternativeMethods(password, ReverificationStage.FIRST_FACTOR)
    )

    viewModel.verifyPassword("correct horse")
    advanceUntilIdle()

    assertEquals(
      listOf(ReverificationDestination.FactorEntry(totp, ReverificationStage.SECOND_FACTOR)),
      viewModel.state.value.backStack,
    )
  }

  @Test
  fun aTypedPasswordStaysWhileTheUserLooksAtOtherMethodsAndLeavesWithItsScreen() = runTest {
    prefersPassword = true
    val viewModel = startedViewModel()
    advanceUntilIdle()
    val passwordEntry = viewModel.top!!
    val otherMethods =
      ReverificationDestination.AlternativeMethods(password, ReverificationStage.FIRST_FACTOR)
    val emailEntry = ReverificationDestination.FactorEntry(email, ReverificationStage.FIRST_FACTOR)

    viewModel.updateSecretInput(passwordEntry, "correct horse")
    viewModel.navigate(otherMethods)
    viewModel.navigate(emailEntry)
    viewModel.navigateBack()
    viewModel.navigateBack()

    assertEquals(mapOf(passwordEntry to "correct horse"), viewModel.state.value.secretInput)

    viewModel.navigate(otherMethods)
    viewModel.navigateBack()
    viewModel.navigate(emailEntry)
    viewModel.updateSecretInput(emailEntry, "123")
    viewModel.navigateBack()

    assertEquals(mapOf(passwordEntry to "correct horse"), viewModel.state.value.secretInput)
  }

  @Test
  fun choosingAMethodAlreadyOnTheBackStackReturnsToIt() = runTest {
    prefersPassword = true
    val viewModel = startedViewModel()
    advanceUntilIdle()
    val passwordEntry = viewModel.top!!
    val emailEntry = ReverificationDestination.FactorEntry(email, ReverificationStage.FIRST_FACTOR)
    viewModel.updateSecretInput(passwordEntry, "correct horse")

    viewModel.navigate(
      ReverificationDestination.AlternativeMethods(password, ReverificationStage.FIRST_FACTOR)
    )
    viewModel.navigate(emailEntry)
    viewModel.navigate(
      ReverificationDestination.AlternativeMethods(email, ReverificationStage.FIRST_FACTOR)
    )
    viewModel.navigate(passwordEntry)

    assertEquals(listOf(passwordEntry), viewModel.state.value.backStack)
    assertEquals(mapOf(passwordEntry to "correct horse"), viewModel.state.value.secretInput)
  }

  @Test
  fun aNewPasswordLastsOnlyWhileItsScreenIsOnTheBackStack() = runTest {
    val viewModel = startedViewModel()
    advanceUntilIdle()
    viewModel.navigate(ReverificationDestination.NewPassword(resetEmail, PasswordResetReason.PWNED))
    viewModel.updateNewPassword("Fresh-Evidence-0000")
    viewModel.navigate(
      ReverificationDestination.FactorEntry(resetEmail, ReverificationStage.FIRST_FACTOR)
    )

    viewModel.navigateBack()
    assertEquals("Fresh-Evidence-0000", viewModel.state.value.newPassword.password)

    viewModel.navigateBack()
    assertEquals(NewPasswordState(), viewModel.state.value.newPassword)
  }

  @Test
  fun aRequestThatEndsLateLeavesANewerRequestLoading() = runTest {
    prefersPassword = true
    val passkey = Factor(strategy = Strategy.Passkey.value)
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
    viewModel.verifyPassword("wrong horse")
    advanceUntilIdle()
    viewModel.navigate(
      ReverificationDestination.FactorEntry(passkey, ReverificationStage.FIRST_FACTOR)
    )
    viewModel.verifyWithCredential(passkey, ReverificationStage.FIRST_FACTOR)
    advanceUntilIdle()

    passwordCheck.complete(Unit)
    advanceUntilIdle()

    assertTrue(viewModel.state.value.screen.isLoading)
    passkeyPrompt.complete(Unit)
    advanceUntilIdle()
    assertFalse(viewModel.state.value.screen.isLoading)
  }

  @Test
  fun anEarlierPasswordCheckDoesNotOverwriteASecondTryOnTheSameScreen() = runTest {
    prefersPassword = true
    val checks = listOf(CompletableDeferred<Unit>(), CompletableDeferred<Unit>())
    var calls = 0
    val viewModel = startedViewModel()
    coEvery { session.verifyWithPassword(any()) } coAnswers
      {
        checks[calls++].await()
        failure("form_password_incorrect")
      }
    advanceUntilIdle()
    viewModel.verifyPassword("first try")
    advanceUntilIdle()
    viewModel.navigate(
      ReverificationDestination.AlternativeMethods(password, ReverificationStage.FIRST_FACTOR)
    )
    viewModel.navigateBack()
    viewModel.verifyPassword("second try")
    advanceUntilIdle()

    checks[0].complete(Unit)
    advanceUntilIdle()

    assertTrue(viewModel.state.value.screen.isLoading)
    assertNull(viewModel.state.value.screen.fieldError)
    checks[1].complete(Unit)
    advanceUntilIdle()
    assertFalse(viewModel.state.value.screen.isLoading)
    assertEquals("form_password_incorrect", viewModel.state.value.screen.fieldError)
  }

  @Test
  fun aLateSuccessMovesOnWithoutLettingTheOtherTryResetTheNextStep() = runTest {
    prefersPassword = true
    val checks = listOf(CompletableDeferred<Unit>(), CompletableDeferred<Unit>())
    var calls = 0
    val viewModel = startedViewModel()
    coEvery { session.verifyWithPassword(any()) } coAnswers
      {
        checks[calls++].await()
        ClerkResult.success(verification(SessionVerification.Status.NEEDS_SECOND_FACTOR))
      }
    advanceUntilIdle()
    viewModel.verifyPassword("first try")
    advanceUntilIdle()
    viewModel.navigate(
      ReverificationDestination.AlternativeMethods(password, ReverificationStage.FIRST_FACTOR)
    )
    viewModel.navigateBack()
    viewModel.verifyPassword("second try")
    advanceUntilIdle()

    checks[0].complete(Unit)
    advanceUntilIdle()
    val totpEntry = ReverificationDestination.FactorEntry(totp, ReverificationStage.SECOND_FACTOR)
    assertEquals(listOf(totpEntry), viewModel.state.value.backStack)
    assertFalse(viewModel.state.value.screen.isLoading)
    val otherMethods =
      ReverificationDestination.AlternativeMethods(totp, ReverificationStage.SECOND_FACTOR)
    viewModel.navigate(otherMethods)

    checks[1].complete(Unit)
    advanceUntilIdle()

    assertEquals(listOf(totpEntry, otherMethods), viewModel.state.value.backStack)
  }

  @Test
  fun anEarlierCodeCheckDoesNotOverwriteASecondTryOnTheSameScreen() = runTest {
    val checks = listOf(CompletableDeferred<Unit>(), CompletableDeferred<Unit>())
    var calls = 0
    val viewModel = startedViewModel()
    coEvery { session.verifyWithEmailCode(any()) } coAnswers
      {
        checks[calls++].await()
        failure("form_code_incorrect")
      }
    advanceUntilIdle()
    viewModel.verifyCode(email, ReverificationStage.FIRST_FACTOR, "111111")
    advanceUntilIdle()
    viewModel.navigate(
      ReverificationDestination.AlternativeMethods(email, ReverificationStage.FIRST_FACTOR)
    )
    viewModel.navigateBack()
    viewModel.verifyCode(email, ReverificationStage.FIRST_FACTOR, "222222")
    advanceUntilIdle()

    checks[0].complete(Unit)
    advanceUntilIdle()

    assertEquals(VerificationUiState.Verifying, viewModel.state.value.screen.codeState)
    checks[1].complete(Unit)
    advanceUntilIdle()
    assertEquals(VerificationUiState.IncorrectCode, viewModel.state.value.screen.codeState)
  }

  @Test
  fun noUsableFactorGoesToGetHelp() = runTest {
    val viewModel =
      startedViewModel(
        verification(SessionVerification.Status.NEEDS_FIRST_FACTOR, firstFactors = emptyList())
      )
    advanceUntilIdle()

    assertEquals(listOf(ReverificationDestination.GetHelp), viewModel.state.value.backStack)
  }

  @Test
  fun aRepeatedFirstFactorStatusKeepsTheCurrentStep() = runTest {
    prefersPassword = true
    val viewModel = startedViewModel()
    coEvery { session.verifyWithPassword(any()) } returns
      ClerkResult.success(verification(SessionVerification.Status.NEEDS_FIRST_FACTOR))
    advanceUntilIdle()
    val alternatives =
      ReverificationDestination.AlternativeMethods(password, ReverificationStage.FIRST_FACTOR)
    viewModel.navigate(alternatives)

    viewModel.verifyPassword("correct horse")
    advanceUntilIdle()

    assertEquals(alternatives, viewModel.top)
  }

  @Test
  fun completingFetchesAFreshTokenAndFinishes() = runTest {
    prefersPassword = true
    val viewModel = startedViewModel()
    coEvery { session.verifyWithPassword(any()) } returns
      ClerkResult.success(verification(SessionVerification.Status.COMPLETE))
    advanceUntilIdle()

    viewModel.verifyPassword("correct horse")
    advanceUntilIdle()

    coVerify { session.fetchToken(match { it.skipCache }) }
    assertEquals(ReverificationPhase.Complete("sess_1"), viewModel.state.value.phase)
  }

  @Test
  fun anUnknownStatusFails() = runTest {
    val viewModel = startedViewModel(verification(SessionVerification.Status.UNKNOWN))
    advanceUntilIdle()

    assertEquals(
      ReverificationPhase.Failed::class,
      viewModel.state.value.phase::class,
    )
  }

  @Test
  fun aFailedStartShowsItsError() = runTest {
    coEvery { session.startVerification(any()) } returns failure("session_exists")
    val viewModel =
      ReverificationViewModel(
        level = SessionVerification.Level.SECOND_FACTOR,
        sessionId = "sess_1",
        currentSession = { session },
        prefersPassword = { false },
        hasLocalBiometricCredential = { false },
        ioDispatcher = dispatcher,
      )
    advanceUntilIdle()

    assertEquals(ReverificationPhase.Failed("session_exists"), viewModel.state.value.phase)
  }

  @Test
  fun aPwnedPasswordOffersAResetOnlyWhenTheInstanceHasOne() = runTest {
    prefersPassword = true
    coEvery { session.verifyWithPassword(any()) } returns failure("form_password_pwned")
    val withReset = startedViewModel()
    advanceUntilIdle()
    withReset.verifyPassword("password123")
    advanceUntilIdle()

    assertEquals(PasswordResetReason.PWNED, withReset.state.value.screen.passwordResetReason)
    assertEquals("form_password_pwned", withReset.state.value.screen.fieldError)

    val withoutReset =
      startedViewModel(
        verification(
          SessionVerification.Status.NEEDS_FIRST_FACTOR,
          firstFactors = listOf(email, password),
        )
      )
    advanceUntilIdle()
    withoutReset.verifyPassword("password123")
    advanceUntilIdle()

    assertNull(withoutReset.state.value.screen.passwordResetReason)
  }

  @Test
  fun aRejectedNewPasswordReturnsToItsScreenWithTheError() = runTest {
    val viewModel = startedViewModel()
    coEvery { session.verifyWithResetPasswordEmailCode(any(), any(), any()) } returns
      failure("form_password_length_too_short", paramName = "password")
    advanceUntilIdle()
    val newPassword = ReverificationDestination.NewPassword(resetEmail, PasswordResetReason.PWNED)
    viewModel.navigate(newPassword)
    viewModel.updateNewPassword("short")
    viewModel.navigate(
      ReverificationDestination.FactorEntry(resetEmail, ReverificationStage.FIRST_FACTOR)
    )

    viewModel.verifyCode(resetEmail, ReverificationStage.FIRST_FACTOR, "424242")
    advanceUntilIdle()

    coVerify { session.verifyWithResetPasswordEmailCode("424242", "short", false) }
    assertEquals(newPassword, viewModel.top)
    assertEquals("form_password_length_too_short", viewModel.state.value.newPassword.error)
  }

  @Test
  fun anIncorrectCodeMarksTheCodeIncorrect() = runTest {
    val viewModel = startedViewModel()
    coEvery { session.verifyWithEmailCode(any()) } returns failure("form_code_incorrect")
    advanceUntilIdle()

    viewModel.verifyCode(email, ReverificationStage.FIRST_FACTOR, "111111")
    advanceUntilIdle()

    assertEquals(VerificationUiState.IncorrectCode, viewModel.state.value.screen.codeState)
  }

  @Test
  fun aCodeIsSentOncePerFactorUntilTheUserAsksAgain() = runTest {
    val viewModel = startedViewModel()
    coEvery { session.sendEmailCode(any()) } returns
      ClerkResult.success(verification(SessionVerification.Status.NEEDS_FIRST_FACTOR))
    advanceUntilIdle()

    viewModel.sendCodeIfNeeded(email, ReverificationStage.FIRST_FACTOR)
    advanceUntilIdle()
    viewModel.sendCodeIfNeeded(email, ReverificationStage.FIRST_FACTOR)
    advanceUntilIdle()
    coVerify(exactly = 1) { session.sendEmailCode("idn_email") }

    viewModel.sendCode(email, ReverificationStage.FIRST_FACTOR)
    advanceUntilIdle()
    coVerify(exactly = 2) { session.sendEmailCode("idn_email") }
  }

  @Test
  fun aCodeThatFailsToSendShowsTheErrorUntilCleared() = runTest {
    val viewModel = startedViewModel()
    coEvery { session.sendEmailCode(any()) } returns failure("too_many_requests")
    advanceUntilIdle()

    viewModel.sendCodeIfNeeded(email, ReverificationStage.FIRST_FACTOR)
    advanceUntilIdle()
    assertEquals("too_many_requests", viewModel.state.value.errorMessage)

    viewModel.clearError()
    assertNull(viewModel.state.value.errorMessage)
  }

  @Test
  fun enteringTheCodeScreenAgainWhileACodeIsSendingDoesNotSendAnother() = runTest {
    val viewModel = startedViewModel()
    coEvery { session.sendEmailCode(any()) } returns
      ClerkResult.success(verification(SessionVerification.Status.NEEDS_FIRST_FACTOR))
    advanceUntilIdle()

    viewModel.sendCodeIfNeeded(email, ReverificationStage.FIRST_FACTOR)
    viewModel.sendCodeIfNeeded(email, ReverificationStage.FIRST_FACTOR)
    advanceUntilIdle()

    coVerify(exactly = 1) { session.sendEmailCode("idn_email") }
  }

  @Test
  fun aCodeThatFailedToSendIsSentAgainOnTheNextVisit() = runTest {
    val viewModel = startedViewModel()
    coEvery { session.sendEmailCode(any()) } returns failure("too_many_requests")
    advanceUntilIdle()

    viewModel.sendCodeIfNeeded(email, ReverificationStage.FIRST_FACTOR)
    advanceUntilIdle()
    viewModel.sendCodeIfNeeded(email, ReverificationStage.FIRST_FACTOR)
    advanceUntilIdle()

    coVerify(exactly = 2) { session.sendEmailCode("idn_email") }
  }

  @Test
  fun aLateIncorrectCodeDoesNotMarkTheScreenTheUserMovedTo() = runTest {
    val viewModel = startedViewModel()
    coEvery { session.verifyWithEmailCode(any()) } returns failure("form_code_incorrect")
    advanceUntilIdle()

    viewModel.verifyCode(email, ReverificationStage.FIRST_FACTOR, "111111")
    viewModel.navigate(
      ReverificationDestination.AlternativeMethods(email, ReverificationStage.FIRST_FACTOR)
    )
    advanceUntilIdle()

    assertEquals(VerificationUiState.Idle, viewModel.state.value.screen.codeState)
  }

  private val phone =
    Factor(
      strategy = Strategy.PhoneCode.value,
      safeIdentifier = "+15555550100",
      phoneNumberId = "idn_phone",
    )

  private val sent =
    ClerkResult.success(verification(SessionVerification.Status.NEEDS_FIRST_FACTOR))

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

    viewModel.sendCodeIfNeeded(email, ReverificationStage.FIRST_FACTOR)
    advanceUntilIdle()
    repeat(3) {
      viewModel.sendCodeIfNeeded(phone, ReverificationStage.FIRST_FACTOR)
      advanceUntilIdle()
      viewModel.sendCodeIfNeeded(email, ReverificationStage.FIRST_FACTOR)
      advanceUntilIdle()
    }
    emailHeld.complete(Unit)
    advanceUntilIdle()

    coVerify(exactly = 0) { session.sendPhoneCode(any()) }
    coVerify(exactly = 2) { session.sendEmailCode("idn_email") }
    viewModel.sendCodeIfNeeded(email, ReverificationStage.FIRST_FACTOR)
    advanceUntilIdle()
    coVerify(exactly = 2) { session.sendEmailCode("idn_email") }
  }

  @Test
  fun aPendingPasskeyPromptDoesNotHoldBackACode() = runTest {
    val passkey = Factor(strategy = Strategy.Passkey.value)
    val passkeyPrompt = CompletableDeferred<Unit>()
    val viewModel = startedViewModel()
    coEvery { session.verifyWithPasskey(any()) } coAnswers
      {
        passkeyPrompt.await()
        failure("passkey_cancelled")
      }
    coEvery { session.sendPhoneCode(any()) } returns sent
    advanceUntilIdle()

    viewModel.verifyWithCredential(passkey, ReverificationStage.FIRST_FACTOR)
    advanceUntilIdle()
    viewModel.sendCodeIfNeeded(phone, ReverificationStage.FIRST_FACTOR)
    advanceUntilIdle()

    coVerify(exactly = 1) { session.sendPhoneCode("idn_phone") }
    passkeyPrompt.complete(Unit)
    advanceUntilIdle()
  }

  @Test
  fun aPasskeyAttemptMakesTheCodeScreenSendANewCode() = runTest {
    val passkey = Factor(strategy = Strategy.Passkey.value)
    val viewModel = startedViewModel()
    val emailHeld = holdFirstEmailCode()
    coEvery { session.verifyWithPasskey(any()) } returns failure("passkey_cancelled")
    advanceUntilIdle()

    viewModel.sendCodeIfNeeded(email, ReverificationStage.FIRST_FACTOR)
    advanceUntilIdle()
    viewModel.verifyWithCredential(passkey, ReverificationStage.FIRST_FACTOR)
    emailHeld.complete(Unit)
    advanceUntilIdle()
    viewModel.sendCodeIfNeeded(email, ReverificationStage.FIRST_FACTOR)
    advanceUntilIdle()

    coVerifyOrder {
      session.sendEmailCode("idn_email")
      session.verifyWithPasskey(any())
      session.sendEmailCode("idn_email")
    }
  }
}
