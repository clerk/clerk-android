package com.clerk.ui.signin.passkey

import app.cash.turbine.test
import com.clerk.api.Clerk
import com.clerk.api.auth.Auth
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.signin.SignIn
import com.clerk.api.signin.authenticateWithPasskey
import com.clerk.ui.auth.AuthenticationViewState
import com.clerk.ui.userprofile.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class PasskeyViewModelTest {

  @get:org.junit.Rule val dispatcherRule = MainDispatcherRule()

  private val auth = mockk<Auth>()

  @BeforeTest
  fun setUp() {
    mockkObject(Clerk)
    mockkStatic("com.clerk.api.signin.SignInPasskeyExtensionsKt")
    every { Clerk.auth } returns auth
  }

  @AfterTest
  fun tearDown() {
    unmockkAll()
  }

  @Test
  fun authenticate_cancellation_resets_to_idle() = runTest {
    coEvery { auth.signInWithPasskey() } returns
      ClerkResult.unknownFailure(credentialFlowThrowable("UserCancelled"))

    val viewModel = PasskeyViewModel()
    viewModel.state.test {
      assertEquals(AuthenticationViewState.Idle, awaitItem())
      viewModel.authenticate()
      assertEquals(AuthenticationViewState.Loading, awaitItem())
      assertEquals(AuthenticationViewState.Idle, awaitItem())
    }
  }

  @Test
  fun authenticate_missing_activity_surfaces_retry_message() = runTest {
    coEvery { auth.signInWithPasskey() } returns
      ClerkResult.unknownFailure(credentialFlowThrowable("MissingActivity"))

    val viewModel = PasskeyViewModel()
    viewModel.state.test {
      assertEquals(AuthenticationViewState.Idle, awaitItem())
      viewModel.authenticate()
      assertEquals(AuthenticationViewState.Loading, awaitItem())
      assertEquals(
        AuthenticationViewState.Error(
          "Authentication requires an active screen. Try again from the app."
        ),
        awaitItem(),
      )
    }
  }

  @Test
  fun authenticate_success_emits_sign_in_success() = runTest {
    val signIn = mockk<SignIn>(relaxed = true)
    coEvery { auth.signInWithPasskey() } returns ClerkResult.success(signIn)

    val viewModel = PasskeyViewModel()
    viewModel.state.test {
      assertEquals(AuthenticationViewState.Idle, awaitItem())
      viewModel.authenticate()
      assertEquals(AuthenticationViewState.Loading, awaitItem())
      assertEquals(AuthenticationViewState.Success.SignIn(signIn), awaitItem())
    }
  }

  @Test
  fun authenticate_with_existing_sign_in_uses_sign_in_passkey_flow_and_handles_cancellation() =
    runTest {
      val signIn = SignIn(id = "sign_in_123", status = SignIn.Status.NEEDS_FIRST_FACTOR)
      coEvery { signIn.authenticateWithPasskey() } returns
        ClerkResult.unknownFailure(credentialFlowThrowable("UserCancelled"))

      val viewModel = PasskeyViewModel()
      viewModel.state.test {
        assertEquals(AuthenticationViewState.Idle, awaitItem())
        viewModel.authenticate(signIn = signIn)
        assertEquals(AuthenticationViewState.Loading, awaitItem())
        assertEquals(AuthenticationViewState.Idle, awaitItem())
      }

      coVerify(exactly = 1) { signIn.authenticateWithPasskey() }
      coVerify(exactly = 0) { auth.signInWithPasskey(any()) }
    }

  @Test
  fun authenticate_with_existing_sign_in_emits_completed_sign_in() = runTest {
    val signIn = SignIn(id = "sign_in_123", status = SignIn.Status.NEEDS_FIRST_FACTOR)
    val completed = signIn.copy(status = SignIn.Status.COMPLETE)
    coEvery { signIn.authenticateWithPasskey() } returns ClerkResult.success(completed)

    val viewModel = PasskeyViewModel()
    viewModel.state.test {
      assertEquals(AuthenticationViewState.Idle, awaitItem())
      viewModel.authenticate(signIn = signIn)
      assertEquals(AuthenticationViewState.Loading, awaitItem())
      assertEquals(AuthenticationViewState.Success.SignIn(completed), awaitItem())
    }

    coVerify(exactly = 1) { signIn.authenticateWithPasskey() }
    coVerify(exactly = 0) { auth.signInWithPasskey(any()) }
  }

  private fun credentialFlowThrowable(simpleName: String): Throwable =
    Class.forName("com.clerk.api.credentials.CredentialFlowException\$$simpleName")
      .getDeclaredConstructor()
      .apply { isAccessible = true }
      .newInstance() as Throwable
}
