// These tests pin the deprecated entry points until they are removed in the next major.
@file:Suppress("DEPRECATION")

package com.clerk.api.signup

import com.clerk.api.Clerk
import com.clerk.api.auth.types.Strategy
import com.clerk.api.magiclink.NativeMagicLinkService
import com.clerk.api.network.ClerkApi
import com.clerk.api.network.api.SignUpApi
import com.clerk.api.network.model.environment.Environment
import com.clerk.api.network.model.environment.UserSettings
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.verification.Verification
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.storage.StorageHelper
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkAll
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SignUpEmailVerificationStrategyTest {
  private val mockSignUpApi = mockk<SignUpApi>(relaxed = true)
  private val environment = mockk<Environment>(relaxed = true)
  private val userSettings = mockk<UserSettings>(relaxed = true)
  private var previousEnvironment: Environment? = null
  private var previousApplicationId: String? = null

  @Before
  fun setUp() {
    StorageHelper.initialize(RuntimeEnvironment.getApplication())
    StorageHelper.reset(RuntimeEnvironment.getApplication())
    mockkObject(ClerkApi)
    every { ClerkApi.signUp } returns mockSignUpApi
    every { environment.userSettings } returns userSettings
    previousEnvironment = runCatching { Clerk.environment }.getOrNull()
    previousApplicationId = Clerk.applicationId
    Clerk.environment = environment
    NativeMagicLinkService.resetForTests()
  }

  @After
  fun tearDown() {
    Clerk.environment = previousEnvironment
    Clerk.applicationId = previousApplicationId
    NativeMagicLinkService.resetForTests()
    StorageHelper.reset(RuntimeEnvironment.getApplication())
    unmockkAll()
  }

  @Test
  fun emailVerificationStrategyUsesActiveVerificationStrategyWhenPresent() {
    every { userSettings.attributes } returns
      mapOf(
        "email_address" to
          UserSettings.AttributesConfig(
            enabled = true,
            required = true,
            usedForFirstFactor = true,
            firstFactors = listOf(Strategy.EmailCode.value, Strategy.EmailLink.value),
            usedForSecondFactor = false,
            secondFactors = emptyList(),
            verifications = listOf(Strategy.EmailLink.value, Strategy.EmailCode.value),
            verifyAtSignUp = true,
          )
      )
    val signUp =
      signUp(
        verifications =
          mapOf(
            "email_address" to
              Verification(
                status = Verification.Status.UNVERIFIED,
                strategy = Strategy.EmailLink.value,
              )
          )
      )

    assertEquals(Strategy.EmailLink.value, signUp.emailVerificationStrategy)
    assertEquals(
      Strategy.EmailLink.value,
      signUp.emailVerificationStrategyPreferring(Strategy.EmailCode),
    )
  }

  @Test
  fun emailVerificationStrategyFallsBackToEnvironmentStrategiesWhenNoActiveStrategyExists() {
    every { userSettings.attributes } returns
      mapOf(
        "email_address" to
          UserSettings.AttributesConfig(
            enabled = true,
            required = true,
            usedForFirstFactor = true,
            firstFactors = listOf(Strategy.EmailCode.value, Strategy.EmailLink.value),
            usedForSecondFactor = false,
            secondFactors = emptyList(),
            verifications = listOf(Strategy.EmailLink.value, Strategy.EmailCode.value),
            verifyAtSignUp = true,
          )
      )
    val signUp = signUp()

    assertEquals(Strategy.EmailLink.value, signUp.emailVerificationStrategy)
    assertTrue(signUp.isEmailLinkVerificationSupported)
    assertEquals(
      Strategy.EmailCode.value,
      signUp.emailVerificationStrategyPreferring(Strategy.EmailCode),
    )
  }

  @Test
  fun emailVerificationStrategyPreferringTreatsANonEmailPreferenceLikeNull() {
    every { userSettings.attributes } returns
      mapOf(
        "email_address" to
          emailAttributeConfig(listOf(Strategy.EmailLink.value, Strategy.EmailCode.value))
      )
    val signUp = signUp()

    assertEquals(
      signUp.emailVerificationStrategyPreferring(null),
      signUp.emailVerificationStrategyPreferring(Strategy.Password),
    )
    assertEquals(
      Strategy.EmailLink.value,
      signUp.emailVerificationStrategyPreferring(Strategy.Password),
    )
  }

  @Test
  fun prepareVerificationMapsNativeEmailLinkPkceFields() {
    val fieldsSlot = slot<Map<String, String>>()
    val signUp = signUp()

    coEvery { mockSignUpApi.prepareSignUpVerification(signUp.id, capture(fieldsSlot)) } returns
      ClerkResult.success(signUp)

    runBlocking {
      signUp.prepareVerification(
        SignUp.PrepareVerificationParams.Strategy.EmailLink(redirectUrl = "app://clerk-callback")
      )
    }

    coVerify(exactly = 1) { mockSignUpApi.prepareSignUpVerification(signUp.id, any()) }
    assertEquals(Strategy.EmailLink.value, fieldsSlot.captured["strategy"])
    assertEquals("app://clerk-callback", fieldsSlot.captured["redirect_uri"])
    assertEquals("S256", fieldsSlot.captured["code_challenge_method"])
    assertTrue(fieldsSlot.captured["code_challenge"]?.isNotBlank() == true)
  }

  @Test
  fun sendCodeUsesEmailLinkWhenEmailLinkVerificationIsSupported() {
    every { userSettings.attributes } returns
      mapOf("email_address" to emailAttributeConfig(listOf(Strategy.EmailLink.value)))
    Clerk.applicationId = "com.clerk.test"
    val fieldsSlot = slot<Map<String, String>>()
    val signUp = signUp()

    coEvery { mockSignUpApi.prepareSignUpVerification(signUp.id, capture(fieldsSlot)) } returns
      ClerkResult.success(signUp)

    runBlocking { signUp.sendCode { email = "sam@clerk.dev" } }

    coVerify(exactly = 1) { mockSignUpApi.prepareSignUpVerification(signUp.id, any()) }
    assertEquals(Strategy.EmailLink.value, fieldsSlot.captured["strategy"])
    assertTrue(fieldsSlot.captured["redirect_uri"]?.isNotBlank() == true)
    assertEquals("S256", fieldsSlot.captured["code_challenge_method"])
    assertTrue(fieldsSlot.captured["code_challenge"]?.isNotBlank() == true)
  }

  @Test
  fun sendCodeFallsBackToEmailCodeWhenEmailLinkVerificationIsNotSupported() {
    every { userSettings.attributes } returns
      mapOf("email_address" to emailAttributeConfig(listOf(Strategy.EmailCode.value)))
    val fieldsSlot = slot<Map<String, String>>()
    val signUp = signUp()

    coEvery { mockSignUpApi.prepareSignUpVerification(signUp.id, capture(fieldsSlot)) } returns
      ClerkResult.success(signUp)

    runBlocking { signUp.sendCode { email = "sam@clerk.dev" } }

    coVerify(exactly = 1) { mockSignUpApi.prepareSignUpVerification(signUp.id, any()) }
    assertEquals(Strategy.EmailCode.value, fieldsSlot.captured["strategy"])
  }

  @Test
  fun sendCodeUsesPhoneCodeForPhoneVerification() {
    every { userSettings.attributes } returns emptyMap()
    val fieldsSlot = slot<Map<String, String>>()
    val signUp = signUp()

    coEvery { mockSignUpApi.prepareSignUpVerification(signUp.id, capture(fieldsSlot)) } returns
      ClerkResult.success(signUp)

    runBlocking { signUp.sendCode { phone = "+15555550123" } }

    coVerify(exactly = 1) { mockSignUpApi.prepareSignUpVerification(signUp.id, any()) }
    assertEquals(Strategy.PhoneCode.value, fieldsSlot.captured["strategy"])
  }

  @Test
  fun sendCodeUpdatesTheSignUpFirstWhenTheEmailDiffers() {
    every { userSettings.attributes } returns
      mapOf("email_address" to emailAttributeConfig(listOf(Strategy.EmailCode.value)))
    val signUp = signUp()
    val updated = signUp.copy(emailAddress = "new@clerk.dev")
    coEvery { mockSignUpApi.updateSignUp(signUp.id, any()) } returns ClerkResult.success(updated)
    coEvery { mockSignUpApi.prepareSignUpVerification(signUp.id, any()) } returns
      ClerkResult.success(updated)

    runBlocking { signUp.sendCode { email = "new@clerk.dev" } }

    coVerify(exactly = 1) {
      mockSignUpApi.updateSignUp(signUp.id, mapOf("email_address" to "new@clerk.dev"))
    }
    coVerify(exactly = 1) {
      mockSignUpApi.prepareSignUpVerification(signUp.id, match { it["strategy"] == "email_code" })
    }
  }

  @Test
  fun sendCodeDoesNotSendWhenUpdatingTheAddressFails() {
    every { userSettings.attributes } returns emptyMap()
    val signUp = signUp()
    coEvery { mockSignUpApi.updateSignUp(signUp.id, any()) } returns
      ClerkResult.apiFailure(ClerkErrorResponse(errors = emptyList()))

    val result = runBlocking { signUp.sendCode { phone = "+15555550199" } }

    assertTrue(result is ClerkResult.Failure)
    coVerify(exactly = 0) { mockSignUpApi.prepareSignUpVerification(any(), any()) }
  }

  @Test
  fun sendEmailLinkUsesACustomRedirectUrlWhenGiven() {
    val fieldsSlot = slot<Map<String, String>>()
    val signUp = signUp()
    coEvery { mockSignUpApi.prepareSignUpVerification(signUp.id, capture(fieldsSlot)) } returns
      ClerkResult.success(signUp)

    runBlocking { signUp.sendEmailLink(redirectUrl = "myapp://email-link") }

    assertEquals("myapp://email-link", fieldsSlot.captured["redirect_uri"])
  }

  @Test
  fun sendEmailLinkKeepsItsPreviousJvmSignatures() {
    val signUpMethods = Class.forName("com.clerk.api.signup.SignUpKt").declaredMethods
    val signInMethods = Class.forName("com.clerk.api.signin.SignInExtensionsKt").declaredMethods

    assertTrue(
      signUpMethods.any {
        it.name == "sendEmailLink" &&
          it.parameterTypes.toList() ==
            listOf(SignUp::class.java, kotlin.coroutines.Continuation::class.java)
      }
    )
    assertTrue(
      signInMethods.any {
        it.name == "sendEmailLink" &&
          it.parameterTypes.toList() ==
            listOf(
              com.clerk.api.signin.SignIn::class.java,
              String::class.java,
              kotlin.coroutines.Continuation::class.java,
            )
      }
    )
  }

  private fun emailAttributeConfig(verifications: List<String>): UserSettings.AttributesConfig {
    return UserSettings.AttributesConfig(
      enabled = true,
      required = true,
      usedForFirstFactor = true,
      firstFactors = verifications,
      usedForSecondFactor = false,
      secondFactors = emptyList(),
      verifications = verifications,
      verifyAtSignUp = true,
    )
  }

  private fun signUp(verifications: Map<String, Verification?> = emptyMap()): SignUp {
    return SignUp(
      id = "sign_up_123",
      status = SignUp.Status.MISSING_REQUIREMENTS,
      requiredFields = listOf("email_address"),
      optionalFields = emptyList(),
      missingFields = emptyList(),
      unverifiedFields = listOf("email_address"),
      verifications = verifications,
      emailAddress = "sam@clerk.dev",
      phoneNumber = "+15555550123",
      passwordEnabled = false,
    )
  }
}
