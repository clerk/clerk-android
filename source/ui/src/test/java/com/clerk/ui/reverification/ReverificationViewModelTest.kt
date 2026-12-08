package com.clerk.ui.reverification

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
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
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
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
  private val phone =
    Factor(
      strategy = Strategy.PhoneCode.value,
      safeIdentifier = "+15555550100",
      phoneNumberId = "idn_phone",
    )
  private val passkey = Factor(strategy = Strategy.Passkey.value)
  private val resetEmail =
    Factor(strategy = Strategy.ResetPasswordEmailCode.value, emailAddressId = "idn_email")
  private val totp = Factor(strategy = Strategy.Totp.value)
  private var prefersPassword = false
  private val screenStores = mutableMapOf<Pair<ReverificationViewModel, Int>, ViewModelStore>()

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
    screenStores.values.forEach { it.clear() }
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

  private val sent =
    ClerkResult.success(verification(SessionVerification.Status.NEEDS_FIRST_FACTOR))

  private val needsSecondFactor =
    ClerkResult.success(verification(SessionVerification.Status.NEEDS_SECOND_FACTOR))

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
    get() = state.value.backStack.lastOrNull()?.destination

  private val ReverificationViewModel.destinations: List<ReverificationDestination>
    get() = state.value.backStack.map { it.destination }

  private fun firstFactor(factor: Factor) =
    ReverificationDestination.FactorEntry(factor, ReverificationStage.FIRST_FACTOR)

  private fun otherMethods(factor: Factor, stage: ReverificationStage = FIRST) =
    ReverificationDestination.AlternativeMethods(factor, stage)

  private fun ReverificationViewModel.screen(
    entry: ReverificationEntry = state.value.backStack.last()
  ): ReverificationFactorViewModel {
    val destination = entry.destination as ReverificationDestination.FactorEntry
    val flow = this
    val factory =
      object : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T =
          ReverificationFactorViewModel(flow, entry.id, destination.factor, destination.stage) as T
      }
    val store = screenStores.getOrPut(this to entry.id) { ViewModelStore() }
    return ViewModelProvider(store, factory)[ReverificationFactorViewModel::class.java]
  }

  private fun ReverificationViewModel.clearPoppedScreens() {
    val onBackStack = state.value.backStack.map { this to it.id }.toSet()
    screenStores.keys
      .filter { it.first === this && it !in onBackStack }
      .forEach { screenStores.remove(it)?.clear() }
  }

  private fun ReverificationViewModel.pop() {
    navigateBack()
    clearPoppedScreens()
  }

  @Test
  fun needingAFirstFactorShowsTheStartingFactor() = runTest {
    val viewModel = startedViewModel()
    advanceUntilIdle()

    assertEquals(ReverificationPhase.Ready, viewModel.state.value.phase)
    assertEquals(listOf(firstFactor(email)), viewModel.destinations)
  }

  @Test
  fun anInstanceThatPrefersPasswordStartsOnPassword() = runTest {
    prefersPassword = true
    val viewModel = startedViewModel()
    advanceUntilIdle()

    assertEquals(firstFactor(password), viewModel.top)
  }

  @Test
  fun needingASecondFactorReplacesTheFirstFactorSteps() = runTest {
    prefersPassword = true
    val viewModel = startedViewModel()
    coEvery { session.verifyWithPassword(any()) } returns needsSecondFactor
    advanceUntilIdle()
    val passwordScreen = viewModel.screen()
    viewModel.navigate(otherMethods(password))

    passwordScreen.updateInput("correct horse")
    passwordScreen.verifyPassword()
    advanceUntilIdle()

    coVerify { session.verifyWithPassword("correct horse") }
    assertEquals(
      listOf(ReverificationDestination.FactorEntry(totp, SECOND)),
      viewModel.destinations,
    )
  }

  @Test
  fun noUsableFactorGoesToGetHelp() = runTest {
    val viewModel =
      startedViewModel(
        verification(SessionVerification.Status.NEEDS_FIRST_FACTOR, firstFactors = emptyList())
      )
    advanceUntilIdle()

    assertEquals(listOf(ReverificationDestination.GetHelp), viewModel.destinations)
  }

  @Test
  fun aRepeatedFirstFactorStatusKeepsTheCurrentStep() = runTest {
    prefersPassword = true
    val viewModel = startedViewModel()
    coEvery { session.verifyWithPassword(any()) } returns sent
    advanceUntilIdle()
    val passwordScreen = viewModel.screen()
    viewModel.navigate(otherMethods(password))

    passwordScreen.verifyPassword()
    advanceUntilIdle()

    assertEquals(otherMethods(password), viewModel.top)
  }

  @Test
  fun completingFetchesAFreshTokenAndFinishes() = runTest {
    prefersPassword = true
    val viewModel = startedViewModel()
    coEvery { session.verifyWithPassword(any()) } returns
      ClerkResult.success(verification(SessionVerification.Status.COMPLETE))
    advanceUntilIdle()

    viewModel.screen().verifyPassword()
    advanceUntilIdle()

    coVerify { session.fetchToken(match { it.skipCache }) }
    assertEquals(ReverificationPhase.Complete("sess_1"), viewModel.state.value.phase)
  }

  @Test
  fun anUnknownStatusFails() = runTest {
    val viewModel = startedViewModel(verification(SessionVerification.Status.UNKNOWN))
    advanceUntilIdle()

    assertEquals(ReverificationPhase.Failed::class, viewModel.state.value.phase::class)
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
    val withResetScreen = withReset.screen()
    withResetScreen.verifyPassword()
    advanceUntilIdle()

    assertEquals(PasswordResetReason.PWNED, withResetScreen.state.value.passwordResetReason)
    assertEquals("form_password_pwned", withResetScreen.state.value.fieldError)

    val withoutReset =
      startedViewModel(
        verification(
          SessionVerification.Status.NEEDS_FIRST_FACTOR,
          firstFactors = listOf(email, password),
        )
      )
    advanceUntilIdle()
    val withoutResetScreen = withoutReset.screen()
    withoutResetScreen.verifyPassword()
    advanceUntilIdle()

    assertNull(withoutResetScreen.state.value.passwordResetReason)
  }

  @Test
  fun typingClearsThePasswordError() = runTest {
    prefersPassword = true
    coEvery { session.verifyWithPassword(any()) } returns failure("form_password_pwned")
    val viewModel = startedViewModel()
    advanceUntilIdle()
    val passwordScreen = viewModel.screen()
    passwordScreen.verifyPassword()
    advanceUntilIdle()

    passwordScreen.updateInput("another try")

    assertNull(passwordScreen.state.value.fieldError)
    assertNull(passwordScreen.state.value.passwordResetReason)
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
    viewModel.navigate(firstFactor(resetEmail))

    viewModel.screen().verifyCode("424242")
    advanceUntilIdle()

    coVerify { session.verifyWithResetPasswordEmailCode("424242", "short", false) }
    assertEquals(newPassword, viewModel.top)
    assertEquals("form_password_length_too_short", viewModel.state.value.newPassword.error)
  }

  @Test
  fun aNewPasswordLastsOnlyWhileItsScreenIsOnTheBackStack() = runTest {
    val viewModel = startedViewModel()
    advanceUntilIdle()
    viewModel.navigate(ReverificationDestination.NewPassword(resetEmail, PasswordResetReason.PWNED))
    viewModel.updateNewPassword("Fresh-Evidence-0000")
    viewModel.navigate(firstFactor(resetEmail))

    viewModel.pop()
    assertEquals("Fresh-Evidence-0000", viewModel.state.value.newPassword.password)

    viewModel.pop()
    assertEquals(NewPasswordState(), viewModel.state.value.newPassword)
  }

  @Test
  fun aTypedPasswordStaysOnItsScreenWhileTheUserLooksAtOtherMethods() = runTest {
    prefersPassword = true
    val viewModel = startedViewModel()
    advanceUntilIdle()
    val passwordScreen = viewModel.screen()
    passwordScreen.updateInput("correct horse")

    viewModel.navigate(otherMethods(password))
    viewModel.navigate(firstFactor(email))
    viewModel.pop()
    viewModel.pop()

    assertSame(passwordScreen, viewModel.screen())
    assertEquals("correct horse", viewModel.screen().state.value.input)
  }

  @Test
  fun theSameMethodChosenTwiceKeepsSeparateInput() = runTest {
    prefersPassword = true
    val viewModel = startedViewModel()
    advanceUntilIdle()
    val firstVisit = viewModel.screen()
    firstVisit.updateInput("correct horse")

    viewModel.navigate(otherMethods(password))
    viewModel.navigate(firstFactor(email))
    viewModel.navigate(otherMethods(email))
    viewModel.navigate(firstFactor(password))
    val secondVisit = viewModel.screen()

    assertNotSame(firstVisit, secondVisit)
    assertEquals("", secondVisit.state.value.input)
    secondVisit.updateInput("battery staple")
    repeat(4) { viewModel.pop() }
    assertEquals(listOf(firstFactor(password)), viewModel.destinations)
    assertEquals("correct horse", viewModel.screen().state.value.input)
  }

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

    viewModel.sendCodeIfNeeded(email, FIRST)
    advanceUntilIdle()
    assertEquals("too_many_requests", viewModel.state.value.errorMessage)

    viewModel.clearError()
    assertNull(viewModel.state.value.errorMessage)
  }

  @Test
  fun enteringTheCodeScreenAgainWhileACodeIsSendingDoesNotSendAnother() = runTest {
    val viewModel = startedViewModel()
    coEvery { session.sendEmailCode(any()) } returns sent
    advanceUntilIdle()

    viewModel.sendCodeIfNeeded(email, FIRST)
    viewModel.sendCodeIfNeeded(email, FIRST)
    advanceUntilIdle()

    coVerify(exactly = 1) { session.sendEmailCode("idn_email") }
  }

  @Test
  fun aCodeThatFailedToSendIsSentAgainOnTheNextVisit() = runTest {
    val viewModel = startedViewModel()
    coEvery { session.sendEmailCode(any()) } returns failure("too_many_requests")
    advanceUntilIdle()

    viewModel.sendCodeIfNeeded(email, FIRST)
    advanceUntilIdle()
    viewModel.sendCodeIfNeeded(email, FIRST)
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

    viewModel.sendCodeIfNeeded(email, FIRST)
    advanceUntilIdle()
    repeat(3) {
      viewModel.sendCodeIfNeeded(phone, FIRST)
      advanceUntilIdle()
      viewModel.sendCodeIfNeeded(email, FIRST)
      advanceUntilIdle()
    }
    emailHeld.complete(Unit)
    advanceUntilIdle()

    coVerify(exactly = 0) { session.sendPhoneCode(any()) }
    coVerify(exactly = 2) { session.sendEmailCode("idn_email") }
    viewModel.sendCodeIfNeeded(email, FIRST)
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
    viewModel.sendCodeIfNeeded(phone, FIRST)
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
    viewModel.sendCodeIfNeeded(email, FIRST)
    advanceUntilIdle()
    viewModel.navigate(firstFactor(passkey))

    viewModel.screen().verifyWithCredential()
    emailHeld.complete(Unit)
    advanceUntilIdle()
    viewModel.sendCodeIfNeeded(email, FIRST)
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

  private companion object {
    val FIRST = ReverificationStage.FIRST_FACTOR
    val SECOND = ReverificationStage.SECOND_FACTOR
  }
}
