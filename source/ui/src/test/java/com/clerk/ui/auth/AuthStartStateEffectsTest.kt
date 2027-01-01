package com.clerk.ui.auth

import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.test.junit4.v2.createComposeRule
import com.clerk.api.auth.types.Strategy
import com.clerk.api.network.model.factor.Factor
import com.clerk.api.signin.SignIn
import com.clerk.api.signup.SignUp
import io.mockk.mockk
import io.mockk.verify
import kotlin.test.Test
import kotlin.test.assertEquals
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AuthStartStateEffectsTest {

  @get:Rule val composeTestRule = createComposeRule()

  private val authState = mockk<AuthState>(relaxed = true)
  private val signIn =
    SignIn(
      id = "sign_in_1",
      status = SignIn.Status.NEEDS_SECOND_FACTOR,
      supportedSecondFactors = listOf(Factor(strategy = Strategy.Totp.value)),
    )
  private val signUp =
    SignUp(
      id = "sign_up_1",
      status = SignUp.Status.MISSING_REQUIREMENTS,
      requiredFields = listOf("first_name"),
      optionalFields = emptyList(),
      missingFields = listOf("first_name"),
      unverifiedFields = emptyList(),
      verifications = emptyMap(),
      passwordEnabled = false,
    )

  @Test
  fun oauthSignInSuccessRoutesOnceAndResetsTheState() {
    val resetCalls = compose(AuthStartViewModel.AuthState.OAuthState.SignInSuccess(signIn))

    verify(exactly = 1) { authState.setToStepForStatus(signIn, any(), any()) }
    assertEquals(1, resetCalls())
  }

  @Test
  fun oauthSignUpSuccessRoutesOnceAndResetsTheState() {
    val resetCalls = compose(AuthStartViewModel.AuthState.OAuthState.SignUpSuccess(signUp))

    verify(exactly = 1) { authState.setToStepForStatus(signUp, any(), any()) }
    assertEquals(1, resetCalls())
  }

  @Test
  fun identifierSignInSuccessRoutesOnceAndResetsTheState() {
    val resetCalls = compose(AuthStartViewModel.AuthState.Success.SignInSuccess(signIn))

    verify(exactly = 1) { authState.setToStepForStatus(signIn, any(), any()) }
    assertEquals(1, resetCalls())
  }

  @Test
  fun loadingStateNeitherRoutesNorResets() {
    val resetCalls = compose(AuthStartViewModel.AuthState.OAuthState.Loading)

    verify(exactly = 0) { authState.setToStepForStatus(any<SignIn>(), any(), any()) }
    assertEquals(0, resetCalls())
  }

  private fun compose(state: AuthStartViewModel.AuthState): () -> Int {
    var resetCalls = 0
    composeTestRule.setContent {
      AuthStartStateEffects(
        authState = authState,
        state = state,
        snackbarHostState = SnackbarHostState(),
        onAuthComplete = {},
        onReset = { resetCalls++ },
      )
    }
    composeTestRule.waitForIdle()
    return { resetCalls }
  }
}
