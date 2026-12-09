package com.clerk.api.passkeys

import android.app.Activity
import androidx.credentials.GetCredentialRequest
import androidx.credentials.GetCredentialResponse
import androidx.credentials.GetPublicKeyCredentialOption
import androidx.credentials.PublicKeyCredential
import androidx.credentials.exceptions.GetCredentialCancellationException
import com.clerk.api.Clerk
import com.clerk.api.credentials.CredentialFlowException
import com.clerk.api.network.ClerkApi
import com.clerk.api.network.api.SignInApi
import com.clerk.api.network.model.client.Client
import com.clerk.api.network.model.factor.Factor
import com.clerk.api.network.model.verification.Verification
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.signin.SignIn
import com.clerk.api.signin.alternativeFirstFactors
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkAll
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class PasskeyFirstFactorAuthenticationTest {

  private lateinit var mockActivity: Activity
  private lateinit var mockCredentialManager: PasskeyCredentialManager
  private lateinit var mockSignInApi: SignInApi

  @Before
  fun setup() {
    mockActivity = mockk(relaxed = true)
    mockCredentialManager = mockk(relaxed = true)
    mockSignInApi = mockk(relaxed = true)

    mockkObject(Clerk, ClerkApi)
    every { Clerk.credentialActivity() } returns mockActivity
    every { Clerk.baseUrl } returns "https://test.clerk.com"
    every { ClerkApi.signIn } returns mockSignInApi

    GoogleCredentialAuthenticationService.setCredentialManager(mockCredentialManager)
  }

  @After
  fun tearDown() {
    GoogleCredentialAuthenticationService.setCredentialManager(PasskeyCredentialManagerImpl())
    unmockkAll()
    Clerk.stateStore.reset()
  }

  @Test
  fun `authenticateWithPasskey uses existing sign in and server allowed credentials`() = runTest {
    val authResponseJson = """{"type":"public-key","id":"user-passkey-1"}"""
    val signIn = identifiedSignIn()
    val preparedSignIn =
      signIn.copy(firstFactorVerification = Verification(nonce = NONCE, strategy = "passkey"))
    val completedSignIn = preparedSignIn.copy(status = SignIn.Status.COMPLETE)
    val requestSlot = slot<GetCredentialRequest>()
    val credential = mockk<PublicKeyCredential>()
    val response = mockk<GetCredentialResponse>()
    every { credential.authenticationResponseJson } returns authResponseJson
    every { response.credential } returns credential

    coEvery { mockCredentialManager.getCredential(any(), capture(requestSlot)) } returns response
    coEvery {
      mockSignInApi.prepareSignInFirstFactor(SIGN_IN_ID, mapOf("strategy" to "passkey"))
    } returns ClerkResult.success(preparedSignIn)
    coEvery {
      mockSignInApi.attemptFirstFactor(
        SIGN_IN_ID,
        mapOf("public_key_credential" to authResponseJson, "strategy" to "passkey"),
      )
    } returns ClerkResult.success(completedSignIn)

    val result = GoogleCredentialAuthenticationService.authenticateWithPasskey(signIn)

    assertTrue(result is ClerkResult.Success)
    assertEquals(completedSignIn, (result as ClerkResult.Success).value)
    coVerify(exactly = 0) { mockSignInApi.createSignIn(any()) }
    coVerify(exactly = 1) {
      mockSignInApi.prepareSignInFirstFactor(SIGN_IN_ID, mapOf("strategy" to "passkey"))
    }
    val option = requestSlot.captured.credentialOptions.single() as GetPublicKeyCredentialOption
    val requestJson = Json.parseToJsonElement(option.requestJson).jsonObject
    assertEquals("test-challenge", requestJson.getValue("challenge").jsonPrimitive.content)
    assertEquals("passkeys.example.com", requestJson.getValue("rpId").jsonPrimitive.content)
    val allowCredentials = requestJson.getValue("allowCredentials").jsonArray
    assertEquals(
      listOf("user-passkey-1"),
      allowCredentials.map { it.jsonObject.getValue("id").jsonPrimitive.content },
    )
    coVerify(exactly = 1) {
      mockSignInApi.attemptFirstFactor(
        SIGN_IN_ID,
        mapOf("public_key_credential" to authResponseJson, "strategy" to "passkey"),
      )
    }
  }

  @Test
  fun `authenticateWithPasskey cancellation preserves sign in and email alternatives`() = runTest {
    val signIn = identifiedSignIn()
    val preparedSignIn =
      signIn.copy(firstFactorVerification = Verification(nonce = NONCE, strategy = "passkey"))
    Clerk.updateClient(Client(id = "client_123", signIn = signIn))

    coEvery {
      mockSignInApi.prepareSignInFirstFactor(SIGN_IN_ID, mapOf("strategy" to "passkey"))
    } answers
      {
        Clerk.updateClient(Client(id = "client_123", signIn = preparedSignIn))
        ClerkResult.success(preparedSignIn)
      }
    coEvery { mockCredentialManager.getCredential(any(), any()) } throws
      GetCredentialCancellationException()

    val result = GoogleCredentialAuthenticationService.authenticateWithPasskey(signIn)

    assertTrue(result is ClerkResult.Failure)
    assertTrue((result as ClerkResult.Failure).throwable is CredentialFlowException.UserCancelled)
    coVerify(exactly = 0) { mockSignInApi.createSignIn(any()) }
    coVerify(exactly = 0) { mockSignInApi.attemptFirstFactor(any(), any()) }
    val currentSignIn = Clerk.client.signIn
    assertEquals(SIGN_IN_ID, currentSignIn?.id)
    assertEquals("user@example.com", currentSignIn?.identifier)
    assertEquals(
      listOf(EMAIL_LINK_FACTOR, EMAIL_CODE_FACTOR),
      currentSignIn?.alternativeFirstFactors(PASSKEY_FACTOR),
    )
  }

  @Test
  fun `authenticateWithPasskey first factor rethrows coroutine cancellation`() = runTest {
    val signIn = identifiedSignIn()
    coEvery {
      mockSignInApi.prepareSignInFirstFactor(SIGN_IN_ID, mapOf("strategy" to "passkey"))
    } returns
      ClerkResult.success(
        signIn.copy(firstFactorVerification = Verification(nonce = NONCE, strategy = "passkey"))
      )
    coEvery { mockCredentialManager.getCredential(any(), any()) } throws
      CancellationException("caller cancelled")

    val thrown = runCatching {
      GoogleCredentialAuthenticationService.authenticateWithPasskey(signIn)
    }
      .exceptionOrNull()

    assertTrue(thrown is CancellationException)
  }

  @Test
  fun `authenticateWithPasskey first factor fails when no activity is available`() = runTest {
    every { Clerk.credentialActivity() } returns null

    val result = GoogleCredentialAuthenticationService.authenticateWithPasskey(identifiedSignIn())

    assertTrue(result is ClerkResult.Failure)
    assertTrue((result as ClerkResult.Failure).throwable is CredentialFlowException.MissingActivity)
    coVerify(exactly = 0) { mockSignInApi.prepareSignInFirstFactor(any(), any()) }
    coVerify(exactly = 0) { mockSignInApi.createSignIn(any()) }
  }

  private fun identifiedSignIn(): SignIn =
    SignIn(
      id = SIGN_IN_ID,
      status = SignIn.Status.NEEDS_FIRST_FACTOR,
      identifier = "user@example.com",
      supportedFirstFactors = listOf(PASSKEY_FACTOR, EMAIL_CODE_FACTOR, EMAIL_LINK_FACTOR),
    )

  private companion object {
    const val SIGN_IN_ID = "sign_in_123"
    const val NONCE =
      """{"challenge":"test-challenge","rpId":"passkeys.example.com",""" +
        """"allowCredentials":[{"type":"public-key","id":"user-passkey-1"}]}"""
    val PASSKEY_FACTOR = Factor(strategy = "passkey")
    val EMAIL_CODE_FACTOR =
      Factor(
        strategy = "email_code",
        emailAddressId = "email_123",
        safeIdentifier = "user@example.com",
      )
    val EMAIL_LINK_FACTOR =
      Factor(
        strategy = "email_link",
        emailAddressId = "email_123",
        safeIdentifier = "user@example.com",
      )
  }
}
