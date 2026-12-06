package com.clerk.ui.auth

import androidx.navigation3.runtime.NavBackStack
import androidx.navigation3.runtime.NavKey
import com.clerk.api.auth.types.Strategy
import com.clerk.api.network.model.factor.Factor
import com.clerk.api.signin.SignIn
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AuthStateSignInRoutingTest {

  private val emailCode = emailFactor(Strategy.EmailCode)
  private val emailLink = emailFactor(Strategy.EmailLink)
  private val signIn =
    SignIn(
      id = "sign_in_1",
      status = SignIn.Status.NEEDS_FIRST_FACTOR,
      identifier = EMAIL,
      supportedFirstFactors = listOf(emailCode, emailLink),
    )

  @Test
  fun routesToEmailLinkWhenNoEmailStrategyIsPreferred() {
    val authState = authState(AuthIdentifierConfig())

    authState.setToStepForStatus(signIn, session = null) {}

    assertEquals(AuthDestination.SignInFactorOne(emailLink), authState.backStack.last())
  }

  @Test
  fun routesToEmailCodeWhenEmailCodeIsPreferred() {
    val authState = authState(AuthIdentifierConfig(preferredEmailStrategy = Strategy.EmailCode))

    authState.setToStepForStatus(signIn, session = null) {}

    assertEquals(AuthDestination.SignInFactorOne(emailCode), authState.backStack.last())
  }

  @Test
  fun routesToThePreferredEmailStrategyAfterItChanges() {
    val authState = authState(AuthIdentifierConfig())
    authState.applyIdentifierConfig(
      AuthIdentifierConfig(preferredEmailStrategy = Strategy.EmailCode)
    )

    authState.setToStepForStatus(signIn, session = null) {}

    assertEquals(AuthDestination.SignInFactorOne(emailCode), authState.backStack.last())
  }

  private fun authState(config: AuthIdentifierConfig) =
    AuthState(
      backStack = NavBackStack<NavKey>(AuthDestination.AuthStart),
      sharedPreferences = InMemorySharedPreferences(),
      identifierConfig = config,
    )

  private fun emailFactor(strategy: Strategy) =
    Factor(strategy = strategy.value, emailAddressId = "email_1", safeIdentifier = EMAIL)

  private companion object {
    const val EMAIL = "user+clerk_test@clerk.dev"
  }
}
