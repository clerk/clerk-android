package com.clerk.ui.signup.code

import com.clerk.api.Clerk
import com.clerk.api.auth.Auth
import com.clerk.api.auth.types.Strategy
import com.clerk.api.auth.types.VerificationType
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.error.Error
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.signup.SignUp
import com.clerk.api.signup.emailVerificationStrategyPreferring
import com.clerk.api.signup.sendEmailCode
import com.clerk.api.signup.sendPhoneCode
import com.clerk.api.signup.verifyCode
import com.clerk.ui.auth.AuthenticationViewState
import com.clerk.ui.auth.VerificationUiState
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SignUpCodeViewModelTest {

  private val testDispatcher = StandardTestDispatcher()
  private val signUp = mockk<SignUp>(relaxed = true)
  private val auth = mockk<Auth>(relaxed = true)

  @Before
  fun setup() {
    Dispatchers.setMain(testDispatcher)
    mockkObject(Clerk)
    every { Clerk.auth } returns auth
    every { auth.currentSignUp } returns signUp
    mockkStatic("com.clerk.api.signup.SignUpKt", "com.clerk.api.signup.SignUpExtensionsKt")
    coEvery { signUp.sendEmailCode() } returns ClerkResult.success(signUp)
    coEvery { signUp.sendPhoneCode() } returns ClerkResult.success(signUp)
    coEvery { signUp.verifyCode(any(), any()) } returns ClerkResult.success(signUp)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
    unmockkAll()
  }

  @Test
  fun `prepare sends email code when preferred even with email links enabled`() =
    runTest(testDispatcher) {
      every { signUp.emailVerificationStrategyPreferring(any()) } returns "email_link"
      every { signUp.emailVerificationStrategyPreferring(Strategy.EmailCode) } returns "email_code"
      val viewModel = SignUpCodeViewModel()
      viewModel.prepare(SignUpCodeField.Email("user@example.com"), Strategy.EmailCode)
      advanceUntilIdle()
      coVerify(exactly = 1) { signUp.sendEmailCode() }
      assertEquals(AuthenticationViewState.Idle, viewModel.state.value)
    }

  @Test
  fun `prepare sends the code to the field's channel`() =
    runTest(testDispatcher) {
      val viewModel = SignUpCodeViewModel()

      viewModel.prepare(SignUpCodeField.Phone("+15555550100"))
      advanceUntilIdle()

      coVerify(exactly = 1) { signUp.sendPhoneCode() }
      coVerify(exactly = 0) { signUp.sendEmailCode() }
    }

  @Test
  fun `attempt verifies the code against the field's channel`() =
    runTest(testDispatcher) {
      val viewModel = SignUpCodeViewModel()

      viewModel.attempt("123456", SignUpCodeField.Email("user@example.com"))
      viewModel.attempt("654321", SignUpCodeField.Phone("+15555550100"))
      advanceUntilIdle()

      coVerify(exactly = 1) { signUp.verifyCode("123456", VerificationType.EMAIL) }
      coVerify(exactly = 1) { signUp.verifyCode("654321", VerificationType.PHONE) }
    }

  @Test
  fun `attempt without a sign-up in progress leaves verification idle and returns to the start`() =
    runTest(testDispatcher) {
      every { auth.currentSignUp } returns null
      val viewModel = SignUpCodeViewModel()

      viewModel.attempt("123456", SignUpCodeField.Email("user@example.com"))
      advanceUntilIdle()

      assertEquals(VerificationUiState.Idle, viewModel.verificationState.value)
      assertEquals(AuthenticationViewState.NotStarted, viewModel.state.value)
      coVerify(exactly = 0) { signUp.verifyCode(any(), any()) }
    }

  @Test
  fun `an incorrect code marks the code field and shows no snackbar`() =
    runTest(testDispatcher) {
      coEvery { signUp.verifyCode(any(), any()) } returns
        ClerkResult.apiFailure(
          ClerkErrorResponse(
            errors = listOf(Error(longMessage = "Incorrect code", code = "form_code_incorrect"))
          )
        )
      val viewModel = SignUpCodeViewModel()

      viewModel.attempt("123456", SignUpCodeField.Email("user@example.com"))
      advanceUntilIdle()

      assertEquals(VerificationUiState.IncorrectCode, viewModel.verificationState.value)
      assertEquals(AuthenticationViewState.Idle, viewModel.state.value)
    }

  @Test
  fun `any other failure shows the API message in the snackbar and leaves the code field clean`() =
    runTest(testDispatcher) {
      coEvery { signUp.verifyCode(any(), any()) } returns
        ClerkResult.apiFailure(
          ClerkErrorResponse(
            errors =
              listOf(
                Error(
                  longMessage = "Too many requests, try again later",
                  code = "too_many_requests",
                )
              )
          )
        )
      val viewModel = SignUpCodeViewModel()

      viewModel.attempt("123456", SignUpCodeField.Email("user@example.com"))
      advanceUntilIdle()

      assertEquals(VerificationUiState.Idle, viewModel.verificationState.value)
      assertEquals(
        AuthenticationViewState.Error("Too many requests, try again later"),
        viewModel.state.value,
      )
    }
}
