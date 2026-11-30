package com.clerk.ui.auth

import com.clerk.api.auth.types.Strategy
import com.clerk.api.network.model.factor.Factor
import com.clerk.api.signin.SignIn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class StartingFirstFactorTest {

  private val emailCode = emailFactor(Strategy.EmailCode, id = "email_1")
  private val emailLink = emailFactor(Strategy.EmailLink, id = "email_1")
  private val password = Factor(strategy = Strategy.Password.value)
  private val passkey = Factor(strategy = Strategy.Passkey.value)

  @Test
  fun startsOnEmailLinkWhenNoEmailStrategyIsPreferred() {
    val signIn = signIn(emailCode, emailLink)

    assertEquals(emailLink, signIn.startingFirstFactorPreferring(emailStrategy = null))
  }

  @Test
  fun startsOnEmailCodeWhenEmailCodeIsPreferred() {
    val signIn = signIn(emailCode, emailLink)

    assertEquals(emailCode, signIn.startingFirstFactorPreferring(Strategy.EmailCode))
  }

  @Test
  fun startsOnEmailLinkWhenEmailLinkIsPreferredOverADefaultEmailCode() {
    val signIn = signIn(emailCode, emailLink)

    assertEquals(
      emailLink,
      signIn.startingFirstFactorPreferring(Strategy.EmailLink, default = emailCode),
    )
  }

  @Test
  fun keepsEmailLinkWhenThePreferredEmailCodeIsNotOffered() {
    val signIn = signIn(emailLink, password)

    assertEquals(emailLink, signIn.startingFirstFactorPreferring(Strategy.EmailCode))
  }

  @Test
  fun keepsPasskeyWhenEmailCodeIsPreferred() {
    val signIn = signIn(emailCode, emailLink, passkey)

    assertEquals(passkey, signIn.startingFirstFactorPreferring(Strategy.EmailCode))
  }

  @Test
  fun keepsADefaultPasswordWhenEmailCodeIsPreferred() {
    val signIn = signIn(emailCode, emailLink, password)

    assertEquals(
      password,
      signIn.startingFirstFactorPreferring(Strategy.EmailCode, default = password),
    )
  }

  @Test
  fun ignoresAPreferenceThatIsNotAnEmailStrategy() {
    val signIn = signIn(emailCode, emailLink, password)

    assertEquals(emailLink, signIn.startingFirstFactorPreferring(Strategy.Password))
  }

  @Test
  fun picksTheEmailCodeForTheSameEmailAddressAsTheDefault() {
    val otherEmailCode =
      emailFactor(Strategy.EmailCode, id = "email_2", address = "other@clerk.dev")
    val signIn = signIn(otherEmailCode, emailCode, emailLink)

    assertEquals(emailCode, signIn.startingFirstFactorPreferring(Strategy.EmailCode))
  }

  @Test
  fun keepsEmailLinkWhenEmailCodeIsOnlyOfferedForAnotherEmailAddress() {
    val otherEmailCode =
      emailFactor(Strategy.EmailCode, id = "email_2", address = "other@clerk.dev")
    val signIn = signIn(otherEmailCode, emailLink)

    assertEquals(emailLink, signIn.startingFirstFactorPreferring(Strategy.EmailCode))
  }

  @Test
  fun matchesFactorsBySafeIdentifierWhenTheyHaveNoEmailAddressId() {
    val codeWithoutId = emailFactor(Strategy.EmailCode, id = null)
    val linkWithoutId = emailFactor(Strategy.EmailLink, id = null)
    val signIn = signIn(codeWithoutId, linkWithoutId)

    assertEquals(codeWithoutId, signIn.startingFirstFactorPreferring(Strategy.EmailCode))
  }

  @Test
  fun returnsNullWhenThereIsNoStartingFactor() {
    val signIn = signIn()

    assertNull(signIn.startingFirstFactorPreferring(Strategy.EmailCode))
  }

  private fun signIn(vararg factors: Factor) =
    SignIn(id = "sign_in_1", identifier = EMAIL, supportedFirstFactors = factors.toList())

  private fun emailFactor(strategy: Strategy, id: String?, address: String = EMAIL) =
    Factor(strategy = strategy.value, emailAddressId = id, safeIdentifier = address)

  private companion object {
    const val EMAIL = "user+clerk_test@clerk.dev"
  }
}
