package com.clerk.ui.signin.passkey

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.clerk.api.Clerk
import com.clerk.api.auth.Auth
import com.clerk.api.auth.types.Strategy
import com.clerk.api.network.model.factor.Factor
import com.clerk.api.signin.SignIn
import com.clerk.ui.auth.AuthenticationViewState
import com.clerk.ui.auth.PreviewAuthStateProvider
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.mockk.verify
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SignInFactorOnePasskeyViewTest {

  @get:Rule val composeTestRule = createComposeRule()

  private val auth = mockk<Auth>(relaxed = true)

  @Before
  fun setUp() {
    mockkObject(Clerk)
    every { Clerk.auth } returns auth
  }

  @After
  fun tearDown() {
    unmockkAll()
  }

  @Test
  fun continuePassesCurrentSignInForFirstFactorPasskey() {
    val passkeyFactor = Factor(strategy = Strategy.Passkey.value, safeIdentifier = "sam@clerk.dev")
    val currentSignIn =
      SignIn(
        id = "sign_in_123",
        status = SignIn.Status.NEEDS_FIRST_FACTOR,
        identifier = "sam@clerk.dev",
        supportedFirstFactors =
          listOf(
            passkeyFactor,
            Factor(
              strategy = Strategy.EmailCode.value,
              emailAddressId = "email_123",
              safeIdentifier = "sam@clerk.dev",
            ),
          ),
      )
    every { auth.currentSignIn } returns currentSignIn
    val viewModel = mockk<PasskeyViewModel>(relaxed = true)
    every { viewModel.state } returns MutableStateFlow(AuthenticationViewState.Idle)

    composeTestRule.setContent {
      PreviewAuthStateProvider {
        SignInFactorOnePasskeyViewImpl(
          factor = passkeyFactor,
          isSecondFactor = false,
          viewModel = viewModel,
          onAuthComplete = {},
        )
      }
    }

    composeTestRule.onNodeWithText("Continue").performClick()

    verify(exactly = 1) { viewModel.authenticate(signIn = currentSignIn) }
  }
}
