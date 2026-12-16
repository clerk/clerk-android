package com.clerk.ui.reverification

import com.clerk.api.auth.types.Strategy
import com.clerk.api.network.model.factor.Factor
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.session.SessionVerification
import com.clerk.api.session.fetchToken
import com.clerk.api.session.startVerification
import com.clerk.api.session.verifyWithPassword
import com.clerk.api.session.verifyWithResetPasswordEmailCode
import com.clerk.api.session.verifyWithResetPasswordPhoneCode
import com.clerk.api.session.verifyWithTOTP
import io.mockk.coEvery
import io.mockk.coVerify
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReverificationViewModelTest : ReverificationViewModelTestBase() {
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
  fun aSecondStageLeavesOutBiometricsWhoseCredentialIsGone() = runTest {
    biometricCredential = true
    val trustedDevice = Factor(strategy = Strategy.TrustedDevice.value)
    val viewModel = startedViewModel()
    coEvery { session.verifyWithPassword(any()) } answers
      {
        biometricCredential = false
        ClerkResult.success(
          verification(
            SessionVerification.Status.NEEDS_SECOND_FACTOR,
            secondFactors = listOf(trustedDevice, totp),
          )
        )
      }
    advanceUntilIdle()
    viewModel.navigate(firstFactor(password))
    viewModel.screen().updateInput("correct horse")

    viewModel.screen().verifyPassword()
    advanceUntilIdle()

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
    assertEquals(
      ReverificationPhase.Complete("sess_1", ReverificationResult()),
      viewModel.state.value.phase,
    )
  }

  @Test
  fun completingWithAResetPasswordEmailCodeReportsTheNewPassword() = runTest {
    val viewModel = startedViewModel()
    coEvery { session.verifyWithResetPasswordEmailCode(any(), any(), any()) } returns
      ClerkResult.success(verification(SessionVerification.Status.COMPLETE))
    advanceUntilIdle()
    viewModel.navigate(ReverificationDestination.NewPassword(resetEmail, PasswordResetReason.PWNED))
    viewModel.updateNewPassword("Fresh-Evidence-0000")
    viewModel.updateSignOutOfOtherSessions(true)
    viewModel.navigate(firstFactor(resetEmail))

    viewModel.screen().verifyCode("424242")
    advanceUntilIdle()

    assertEquals(
      ReverificationPhase.Complete(
        "sess_1",
        ReverificationResult(ReverificationResult.PasswordReset("Fresh-Evidence-0000", true)),
      ),
      viewModel.state.value.phase,
    )
  }

  @Test
  fun completingWithAResetPasswordPhoneCodeReportsTheNewPassword() = runTest {
    val resetPhone =
      Factor(strategy = Strategy.ResetPasswordPhoneCode.value, phoneNumberId = "idn_phone")
    val viewModel =
      startedViewModel(
        verification(SessionVerification.Status.NEEDS_FIRST_FACTOR, listOf(phone, resetPhone))
      )
    coEvery { session.verifyWithResetPasswordPhoneCode(any(), any(), any()) } returns
      ClerkResult.success(verification(SessionVerification.Status.COMPLETE))
    advanceUntilIdle()
    viewModel.navigate(ReverificationDestination.NewPassword(resetPhone, PasswordResetReason.PWNED))
    viewModel.updateNewPassword("Fresh-Evidence-0000")
    viewModel.navigate(firstFactor(resetPhone))

    viewModel.screen().verifyCode("424242")
    advanceUntilIdle()

    assertEquals(
      ReverificationPhase.Complete(
        "sess_1",
        ReverificationResult(ReverificationResult.PasswordReset("Fresh-Evidence-0000", false)),
      ),
      viewModel.state.value.phase,
    )
  }

  @Test
  fun aResetBeforeTheSecondFactorIsReportedOnceTheSecondFactorCompletes() = runTest {
    val viewModel = startedViewModel()
    coEvery { session.verifyWithResetPasswordEmailCode(any(), any(), any()) } returns
      needsSecondFactor
    coEvery { session.verifyWithTOTP(any()) } returns
      ClerkResult.success(verification(SessionVerification.Status.COMPLETE))
    advanceUntilIdle()
    viewModel.navigate(ReverificationDestination.NewPassword(resetEmail, PasswordResetReason.PWNED))
    viewModel.updateNewPassword("Fresh-Evidence-0000")
    viewModel.navigate(firstFactor(resetEmail))
    viewModel.screen().verifyCode("424242")
    advanceUntilIdle()

    viewModel.screen().verifyCode("123456")
    advanceUntilIdle()

    assertEquals(
      ReverificationPhase.Complete(
        "sess_1",
        ReverificationResult(ReverificationResult.PasswordReset("Fresh-Evidence-0000", false)),
      ),
      viewModel.state.value.phase,
    )
  }

  @Test
  fun anUnknownStatusFails() = runTest {
    val viewModel = startedViewModel(verification(SessionVerification.Status.UNKNOWN))
    advanceUntilIdle()

    assertEquals(ReverificationPhase.Failed::class, viewModel.state.value.phase::class)
  }

  @Test
  fun startingAResetAsksForTheNewPasswordWhenTheCallerPassedNone() = runTest {
    val viewModel = startedViewModel()
    advanceUntilIdle()

    viewModel.startPasswordReset(resetEmail, PasswordResetReason.PWNED)

    assertEquals(
      ReverificationDestination.NewPassword(resetEmail, PasswordResetReason.PWNED),
      viewModel.top,
    )
  }

  @Test
  fun aResetSavesThePasswordAndSignOutChoiceTheCallerPassed() = runTest {
    val viewModel = startedViewModel(callerPasswordReset = formPasswordReset)
    coEvery { session.verifyWithResetPasswordEmailCode(any(), any(), any()) } returns
      ClerkResult.success(verification(SessionVerification.Status.COMPLETE))
    advanceUntilIdle()

    viewModel.startPasswordReset(resetEmail, PasswordResetReason.PWNED)
    assertEquals(firstFactor(resetEmail), viewModel.top)
    viewModel.screen().verifyCode("424242")
    advanceUntilIdle()

    coVerify { session.verifyWithResetPasswordEmailCode("424242", "Form-Password-1!", true) }
    assertEquals(
      ReverificationPhase.Complete("sess_1", ReverificationResult(formPasswordReset)),
      viewModel.state.value.phase,
    )
  }

  @Test
  fun aRejectedCallerPasswordAsksForANewOneWithClerksError() = runTest {
    prefersPassword = true
    val viewModel = startedViewModel(callerPasswordReset = formPasswordReset)
    coEvery { session.verifyWithResetPasswordEmailCode(any(), any(), any()) } returns
      failure("form_password_length_too_short", paramName = "password")
    advanceUntilIdle()
    viewModel.startPasswordReset(resetEmail, PasswordResetReason.PWNED)

    viewModel.screen().verifyCode("424242")
    advanceUntilIdle()

    assertEquals(
      listOf(
        firstFactor(password),
        ReverificationDestination.NewPassword(resetEmail, PasswordResetReason.PWNED),
      ),
      viewModel.state.value.backStack.map { it.destination },
    )
    assertEquals(
      NewPasswordState(
        password = "Form-Password-1!",
        confirmation = "Form-Password-1!",
        signOutOfOtherSessions = true,
        error = "form_password_length_too_short",
      ),
      viewModel.state.value.newPassword,
    )
    assertEquals(false, viewModel.state.value.resetsWithCallersPassword)
  }

  @Test
  fun aResetAfterTheCallersPasswordWasRejectedAsksForTheNewPassword() = runTest {
    val viewModel = startedViewModel(callerPasswordReset = formPasswordReset)
    coEvery { session.verifyWithResetPasswordEmailCode(any(), any(), any()) } returns
      failure("form_password_length_too_short", paramName = "password")
    advanceUntilIdle()
    viewModel.startPasswordReset(resetEmail, PasswordResetReason.PWNED)
    viewModel.screen().verifyCode("424242")
    advanceUntilIdle()

    viewModel.navigateBack()
    viewModel.startPasswordReset(resetEmail, PasswordResetReason.PWNED)

    assertEquals(
      ReverificationDestination.NewPassword(resetEmail, PasswordResetReason.PWNED),
      viewModel.top,
    )
    assertEquals(NewPasswordState(signOutOfOtherSessions = true), viewModel.state.value.newPassword)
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

    viewModel.navigateBack()
    assertEquals("Fresh-Evidence-0000", viewModel.state.value.newPassword.password)

    viewModel.navigateBack()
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
    viewModel.navigateBack()
    viewModel.navigateBack()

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
}
