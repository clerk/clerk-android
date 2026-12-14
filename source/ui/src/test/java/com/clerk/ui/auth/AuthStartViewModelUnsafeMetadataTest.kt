package com.clerk.ui.auth

import com.clerk.api.Clerk
import com.clerk.api.auth.Auth
import com.clerk.api.network.model.factor.Factor
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.signin.SignIn
import com.clerk.api.signin.authenticateWithEnterpriseSso
import com.clerk.api.sso.OAuthProvider
import com.clerk.api.sso.OAuthResult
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
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AuthStartViewModelUnsafeMetadataTest {

  private val testDispatcher = StandardTestDispatcher()
  private val auth = mockk<Auth>()
  private lateinit var viewModel: AuthStartViewModel

  @Before
  fun setUp() {
    Dispatchers.setMain(testDispatcher)
    mockkObject(Clerk)
    every { Clerk.auth } returns auth
    viewModel = AuthStartViewModel(ioDispatcher = testDispatcher)
  }

  @After
  fun tearDown() {
    Dispatchers.resetMain()
    unmockkAll()
  }

  @Test
  fun oauthSignInPassesUnsafeMetadataForATransferToSignUp() = runTest {
    val metadata = mapOf<String, Any>("source" to "social")
    coEvery { auth.signInWithOAuth(any(), any(), any(), any()) } returns
      ClerkResult.success(OAuthResult(signUp = mockk(relaxed = true)))

    viewModel.authenticateWithSocialProvider(
      provider = OAuthProvider.GITHUB,
      preferGoogleOneTap = false,
      unsafeMetadata = metadata,
    )
    testDispatcher.scheduler.advanceUntilIdle()

    coVerify(exactly = 1) { auth.signInWithOAuth(OAuthProvider.GITHUB, true, any(), metadata) }
  }

  @Test
  fun googleOneTapPassesUnsafeMetadataForATransferToSignUp() = runTest {
    every { Clerk.isGoogleOneTapEnabled } returns true
    val metadata = mapOf<String, Any>("source" to "one_tap")
    coEvery { auth.signInWithGoogleOneTap(any(), any()) } returns
      ClerkResult.success(OAuthResult(signUp = mockk(relaxed = true)))

    viewModel.authenticateWithSocialProvider(
      provider = OAuthProvider.GOOGLE,
      preferGoogleOneTap = true,
      unsafeMetadata = metadata,
    )
    testDispatcher.scheduler.advanceUntilIdle()

    coVerify(exactly = 1) { auth.signInWithGoogleOneTap(true, metadata) }
  }

  @Test
  fun enterpriseSSOPassesUnsafeMetadataForATransferToSignUp() = runTest {
    val metadata = mapOf<String, Any>("source" to "enterprise")
    val signIn =
      SignIn(
        id = "sign_in_enterprise",
        status = SignIn.Status.NEEDS_FIRST_FACTOR,
        identifier = "user@example.com",
        supportedFirstFactors =
          listOf(Factor(strategy = "enterprise_sso", safeIdentifier = "user@example.com")),
      )
    mockkStatic("com.clerk.api.signin.SignInExtensionsKt")
    coEvery { auth.signIn(any()) } returns ClerkResult.success(signIn)
    coEvery {
      signIn.authenticateWithEnterpriseSso(
        transferable = any(),
        redirectUrl = any(),
        enterpriseConnectionId = any(),
        legalAccepted = any(),
        unsafeMetadata = any(),
      )
    } returns ClerkResult.success(OAuthResult(signUp = mockk(relaxed = true)))

    viewModel.startAuth(
      authMode = AuthMode.SignInOrUp,
      isPhoneNumberFieldActive = false,
      phoneNumber = "",
      identifier = "user@example.com",
      unsafeMetadata = metadata,
    )
    testDispatcher.scheduler.advanceUntilIdle()

    coVerify(exactly = 1) {
      signIn.authenticateWithEnterpriseSso(
        transferable = true,
        redirectUrl = any(),
        enterpriseConnectionId = any(),
        legalAccepted = any(),
        unsafeMetadata = metadata,
      )
    }
  }
}
