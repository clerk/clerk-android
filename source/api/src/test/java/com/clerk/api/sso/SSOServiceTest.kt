package com.clerk.api.sso

import android.content.Context
import android.content.Intent
import android.net.Uri
import com.clerk.api.Clerk
import com.clerk.api.auth.Auth
import com.clerk.api.network.ClerkApi
import com.clerk.api.network.api.SignInApi
import com.clerk.api.network.api.SignUpApi
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.error.Error
import com.clerk.api.network.model.verification.Verification
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.network.serialization.LocalFailureCodes
import com.clerk.api.redirect.CallbackOutcome
import com.clerk.api.redirect.PendingRedirect
import com.clerk.api.redirect.RedirectCoordinator
import com.clerk.api.redirect.RedirectState
import com.clerk.api.signin.SignIn
import com.clerk.api.signup.SignUp
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import java.io.IOException
import java.lang.ref.WeakReference
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SSOServiceTest {
  private val signInApi = mockk<SignInApi>()
  private val signUpApi = mockk<SignUpApi>()
  private val auth = mockk<Auth>()
  private lateinit var context: Context

  @Before
  fun setup() {
    RedirectCoordinator.resetForTests()
    context = mockk(relaxed = true)
    mockkObject(Clerk)
    mockkObject(ClerkApi)
    every { Clerk.applicationContext } returns WeakReference(context)
    every { Clerk.auth } returns auth
    justRun { auth.emitAuthError(any()) }
    every { ClerkApi.signIn } returns signInApi
    every { ClerkApi.signUp } returns signUpApi
  }

  @After
  fun tearDown() {
    RedirectCoordinator.resetForTests()
    unmockkAll()
  }

  @Test
  fun `authenticateWithRedirect fails without creating a sign in when strategy is null`() =
    runTest {
      val result = SSOService.authenticateWithRedirect(strategy = null, redirectUrl = REDIRECT_URL)

      val failure = result as ClerkResult.Failure
      assertEquals(ClerkResult.Failure.ErrorType.API, failure.errorType)
      assertEquals(LocalFailureCodes.INVALID_ARGUMENTS, failure.error?.errors?.single()?.code)
      coVerify(exactly = 0) { signInApi.createSignIn(any()) }
      verify(exactly = 0) { context.startActivity(any()) }
      assertFalse(hasPendingSso())
    }

  @Test
  fun `authenticateWithRedirect returns sign in creation failure without launching the browser`() =
    runTest {
      val errorResponse = apiError("form_param_invalid")
      coEvery { signInApi.createSignIn(any()) } returns ClerkResult.apiFailure(errorResponse)

      val result =
        SSOService.authenticateWithRedirect(strategy = "oauth_google", redirectUrl = REDIRECT_URL)

      val failure = result as ClerkResult.Failure
      assertEquals(ClerkResult.Failure.ErrorType.API, failure.errorType)
      assertSame(errorResponse, failure.error)
      verify(exactly = 1) { auth.emitAuthError(match { it.error === errorResponse }) }
      coVerify(exactly = 0) { signInApi.prepareSignInFirstFactor(any(), any()) }
      verify(exactly = 0) { context.startActivity(any()) }
      assertFalse(hasPendingSso())
    }

  @Test
  fun `authenticateWithRedirect returns prepare failure without launching the browser`() = runTest {
    val errorResponse = apiError("strategy_for_user_invalid")
    coEvery { signInApi.createSignIn(any()) } returns ClerkResult.success(createdSignIn())
    coEvery { signInApi.prepareSignInFirstFactor(SIGN_IN_ID, any()) } returns
      ClerkResult.apiFailure(errorResponse)

    val result =
      SSOService.authenticateWithRedirect(strategy = "oauth_google", redirectUrl = REDIRECT_URL)

    val failure = result as ClerkResult.Failure
    assertEquals(ClerkResult.Failure.ErrorType.API, failure.errorType)
    assertSame(errorResponse, failure.error)
    verify(exactly = 1) { auth.emitAuthError(match { it.error === errorResponse }) }
    verify(exactly = 0) { context.startActivity(any()) }
    assertFalse(hasPendingSso())
  }

  @Test
  fun `nonce callback completes pending sign in with the refreshed sign in`() = runTest {
    val currentSignIn = createdSignIn()
    val completedSignIn = SignIn(id = SIGN_IN_ID, status = SignIn.Status.COMPLETE)
    every { auth.currentSignIn } returns currentSignIn
    coEvery { signInApi.fetchSignIn(SIGN_IN_ID, NONCE) } returns
      ClerkResult.success(completedSignIn)
    val startedIntent = slot<Intent>()
    RedirectState.remember(AUTHORIZATION_URL, STATE)

    val pendingResult =
      async(start = CoroutineStart.UNDISPATCHED) {
        SSOService.authenticateWithPreparedRedirect(AUTHORIZATION_URL)
      }
    verify(exactly = 1) { context.startActivity(capture(startedIntent)) }
    assertEquals(
      AUTHORIZATION_URL,
      startedIntent.captured.getStringExtra(SSOManagerActivity.URI_KEY),
    )
    assertTrue(hasPendingSso())

    RedirectCoordinator.dispatch(
      Uri.parse("$CALLBACK_URL?rotating_token_nonce=$NONCE&${RedirectState.QUERY_PARAMETER}=$STATE")
    )

    val result = (pendingResult.await() as ClerkResult.Success).value
    assertSame(completedSignIn, result.signIn)
    assertNull(result.signUp)
    assertFalse(hasPendingSso())
    coVerify(exactly = 1) { signInApi.fetchSignIn(SIGN_IN_ID, NONCE) }
    coVerify(exactly = 0) { signUpApi.createSignUp(any()) }
  }

  @Test
  fun `a redirect this process did not prepare fails without launching the browser`() = runTest {
    val result = SSOService.authenticateWithPreparedRedirect(AUTHORIZATION_URL)

    val failure = result as ClerkResult.Failure
    assertEquals(LocalFailureCodes.REDIRECT_NOT_PREPARED, failure.error?.errors?.single()?.code)
    verify(exactly = 0) { context.startActivity(any()) }
    assertFalse(hasPendingSso())
  }

  @Test
  fun `callback without pending authentication makes no requests`() = runTest {
    every { auth.currentSignIn } returns createdSignIn()

    RedirectCoordinator.dispatch(Uri.parse("$CALLBACK_URL?rotating_token_nonce=$NONCE"))

    assertFalse(hasPendingSso())
    verify(exactly = 0) { auth.currentSignIn }
    coVerify(exactly = 0) { signInApi.fetchSignIn(any(), any()) }
  }

  @Test
  fun `sign up redirect launches external verification url and completes with nonce`() = runTest {
    val createParams = slot<Map<String, String>>()
    val createdSignUp =
      testSignUp(
        verifications =
          mapOf(
            "external_account" to Verification(externalVerificationRedirectUrl = AUTHORIZATION_URL)
          )
      )
    val completedSignUp = testSignUp(status = SignUp.Status.COMPLETE)
    coEvery { signUpApi.createSignUp(capture(createParams)) } returns
      ClerkResult.success(createdSignUp)
    coEvery { signUpApi.fetchSignUp(SIGN_UP_ID, NONCE) } returns
      ClerkResult.success(completedSignUp)
    val startedIntent = slot<Intent>()

    val pendingResult =
      async(start = CoroutineStart.UNDISPATCHED) {
        SSOService.authenticateSignUpWithRedirect(
          strategy = "oauth_google",
          redirectUrl = REDIRECT_URL,
        )
      }
    verify(exactly = 1) { context.startActivity(capture(startedIntent)) }
    assertEquals(
      AUTHORIZATION_URL,
      startedIntent.captured.getStringExtra(SSOManagerActivity.URI_KEY),
    )
    assertEquals("oauth_google", createParams.captured["strategy"])
    val state = redirectStateOf(createParams.captured)

    RedirectCoordinator.dispatch(
      Uri.parse("$CALLBACK_URL?rotating_token_nonce=$NONCE&${RedirectState.QUERY_PARAMETER}=$state")
    )

    val result = (pendingResult.await() as ClerkResult.Success).value
    assertSame(completedSignUp, result.signUp)
    assertNull(result.signIn)
    assertFalse(hasPendingSso())
    coVerify(exactly = 0) { signInApi.fetchSignIn(any(), any()) }
  }

  @Test
  fun `sign up redirect transfers to sign in when external account already exists`() = runTest {
    val createdSignUp =
      testSignUp(
        verifications =
          mapOf(
            "external_account" to Verification(externalVerificationRedirectUrl = AUTHORIZATION_URL)
          )
      )
    val transferableSignUp =
      testSignUp(
        verifications =
          mapOf("external_account" to Verification(status = Verification.Status.TRANSFERABLE))
      )
    val transferredSignIn = SignIn(id = SIGN_IN_ID, status = SignIn.Status.COMPLETE)
    val transferParams = slot<Map<String, String>>()
    val createParams = slot<Map<String, String>>()
    coEvery { signUpApi.createSignUp(capture(createParams)) } returns
      ClerkResult.success(createdSignUp)
    coEvery { signUpApi.fetchSignUp(SIGN_UP_ID, null) } returns
      ClerkResult.success(transferableSignUp)
    coEvery { signInApi.createSignIn(capture(transferParams)) } returns
      ClerkResult.success(transferredSignIn)

    val pendingResult =
      async(start = CoroutineStart.UNDISPATCHED) {
        SSOService.authenticateSignUpWithRedirect(
          strategy = "oauth_google",
          redirectUrl = REDIRECT_URL,
        )
      }

    val state = redirectStateOf(createParams.captured)

    RedirectCoordinator.dispatch(
      Uri.parse(
        "$CALLBACK_URL?__clerk_status=failed&__clerk_error_code=external_account_exists" +
          "&${RedirectState.QUERY_PARAMETER}=$state"
      )
    )

    val result = (pendingResult.await() as ClerkResult.Success).value
    assertSame(transferredSignIn, result.signIn)
    assertNull(result.signUp)
    assertEquals("true", transferParams.captured["transfer"])
    assertFalse(hasPendingSso())
  }

  private fun hasPendingSso(): Boolean = RedirectCoordinator.current() is PendingRedirect.Sso

  private fun redirectStateOf(createParams: Map<String, String>): String {
    val redirectUrl = requireNotNull(createParams["redirect_url"])
    assertTrue(redirectUrl.startsWith(REDIRECT_URL))
    return requireNotNull(RedirectState.of(Uri.parse(redirectUrl)))
  }

  @Test
  fun `bare callback transfers to sign up when the reloaded sign in is transferable`() = runTest {
    val currentSignIn = createdSignIn()
    val transferableSignIn =
      SignIn(
        id = SIGN_IN_ID,
        status = SignIn.Status.NEEDS_FIRST_FACTOR,
        firstFactorVerification = Verification(status = Verification.Status.TRANSFERABLE),
      )
    val createdSignUp = testSignUp(status = SignUp.Status.COMPLETE)
    val transferParams = slot<Map<String, String>>()
    every { auth.currentSignIn } returns currentSignIn
    coEvery { signInApi.fetchSignIn(SIGN_IN_ID, null) } returns
      ClerkResult.success(transferableSignIn)
    coEvery { signUpApi.createSignUp(capture(transferParams)) } returns
      ClerkResult.success(createdSignUp)
    RedirectState.remember(AUTHORIZATION_URL, STATE)

    val pendingResult =
      async(start = CoroutineStart.UNDISPATCHED) {
        SSOService.authenticateWithPreparedRedirect(AUTHORIZATION_URL)
      }

    RedirectCoordinator.dispatch(bareCallback(STATE))

    val result = (pendingResult.await() as ClerkResult.Success).value
    assertSame(createdSignUp, result.signUp)
    assertNull(result.signIn)
    assertEquals("true", transferParams.captured["transfer"])
    assertFalse(transferParams.captured.containsKey("legal_accepted"))
    assertFalse(transferParams.captured.containsKey("unsafe_metadata"))
    assertFalse(hasPendingSso())
    assertNull(RedirectState.expectedFor(AUTHORIZATION_URL))
  }

  @Test
  fun `transfer callback creates the sign up with legal_accepted from the sign in redirect`() =
    runTest {
      val createdSignUp = testSignUp(status = SignUp.Status.COMPLETE)
      val transferParams = slot<Map<String, String>>()
      every { auth.currentSignIn } returns createdSignIn()
      coEvery { signUpApi.createSignUp(capture(transferParams)) } returns
        ClerkResult.success(createdSignUp)
      RedirectState.remember(AUTHORIZATION_URL, STATE)

      val pendingResult =
        async(start = CoroutineStart.UNDISPATCHED) {
          SSOService.authenticateWithPreparedRedirect(AUTHORIZATION_URL, legalAccepted = false)
        }

      RedirectCoordinator.dispatch(
        Uri.parse(
          "$CALLBACK_URL?__clerk_status=failed&__clerk_error_code=external_account_not_found" +
            "&${RedirectState.QUERY_PARAMETER}=$STATE"
        )
      )

      val result = (pendingResult.await() as ClerkResult.Success).value
      assertSame(createdSignUp, result.signUp)
      assertEquals("true", transferParams.captured["transfer"])
      assertEquals("false", transferParams.captured["legal_accepted"])
      coVerify(exactly = 0) { signInApi.fetchSignIn(any(), any()) }
    }

  @Test
  fun `transfer to sign up carries legal_accepted from the sign in redirect`() = runTest {
    val currentSignIn = createdSignIn()
    val transferableSignIn =
      SignIn(
        id = SIGN_IN_ID,
        status = SignIn.Status.NEEDS_FIRST_FACTOR,
        firstFactorVerification = Verification(status = Verification.Status.TRANSFERABLE),
      )
    val createdSignUp = testSignUp(status = SignUp.Status.COMPLETE)
    val transferParams = slot<Map<String, String>>()
    every { auth.currentSignIn } returns currentSignIn
    coEvery { signInApi.fetchSignIn(SIGN_IN_ID, null) } returns
      ClerkResult.success(transferableSignIn)
    coEvery { signUpApi.createSignUp(capture(transferParams)) } returns
      ClerkResult.success(createdSignUp)
    RedirectState.remember(AUTHORIZATION_URL, STATE)

    val pendingResult =
      async(start = CoroutineStart.UNDISPATCHED) {
        SSOService.authenticateWithPreparedRedirect(AUTHORIZATION_URL, legalAccepted = true)
      }

    RedirectCoordinator.dispatch(bareCallback(STATE))

    val result = (pendingResult.await() as ClerkResult.Success).value
    assertSame(createdSignUp, result.signUp)
    assertEquals("true", transferParams.captured["transfer"])
    assertEquals("true", transferParams.captured["legal_accepted"])
  }

  @Test
  fun `transfer to sign up carries unsafe_metadata from the sign in redirect`() = runTest {
    val createdSignUp = testSignUp(status = SignUp.Status.COMPLETE)
    val transferParams = slot<Map<String, String>>()
    every { auth.currentSignIn } returns createdSignIn()
    coEvery { signUpApi.createSignUp(capture(transferParams)) } returns
      ClerkResult.success(createdSignUp)
    RedirectState.remember(AUTHORIZATION_URL, STATE)

    val pendingResult =
      async(start = CoroutineStart.UNDISPATCHED) {
        SSOService.authenticateWithPreparedRedirect(
          AUTHORIZATION_URL,
          unsafeMetadata = mapOf("plan" to "pro", "seats" to 3),
        )
      }

    RedirectCoordinator.dispatch(
      Uri.parse(
        "$CALLBACK_URL?__clerk_status=failed&__clerk_error_code=external_account_not_found" +
          "&${RedirectState.QUERY_PARAMETER}=$STATE"
      )
    )

    val result = (pendingResult.await() as ClerkResult.Success).value
    assertSame(createdSignUp, result.signUp)
    assertEquals("true", transferParams.captured["transfer"])
    assertEquals("""{"plan":"pro","seats":3}""", transferParams.captured["unsafe_metadata"])
  }

  @Test
  fun `sign in to an existing account does not send unsafe_metadata`() = runTest {
    val completedSignIn = SignIn(id = SIGN_IN_ID, status = SignIn.Status.COMPLETE)
    every { auth.currentSignIn } returns createdSignIn()
    coEvery { signInApi.fetchSignIn(SIGN_IN_ID, NONCE) } returns
      ClerkResult.success(completedSignIn)
    RedirectState.remember(AUTHORIZATION_URL, STATE)

    val pendingResult =
      async(start = CoroutineStart.UNDISPATCHED) {
        SSOService.authenticateWithPreparedRedirect(
          AUTHORIZATION_URL,
          unsafeMetadata = mapOf("plan" to "pro"),
        )
      }

    RedirectCoordinator.dispatch(
      Uri.parse("$CALLBACK_URL?rotating_token_nonce=$NONCE&${RedirectState.QUERY_PARAMETER}=$STATE")
    )

    val result = (pendingResult.await() as ClerkResult.Success).value
    assertSame(completedSignIn, result.signIn)
    coVerify(exactly = 0) { signUpApi.createSignUp(any()) }
  }

  @Test
  fun `bare callback cancels when the reloaded sign in is not transferable`() = runTest {
    val currentSignIn = createdSignIn()
    every { auth.currentSignIn } returns currentSignIn
    coEvery { signInApi.fetchSignIn(SIGN_IN_ID, null) } returns ClerkResult.success(currentSignIn)
    RedirectState.remember(AUTHORIZATION_URL, STATE)

    val pendingResult =
      async(start = CoroutineStart.UNDISPATCHED) {
        SSOService.authenticateWithPreparedRedirect(AUTHORIZATION_URL)
      }

    RedirectCoordinator.dispatch(bareCallback(STATE))

    val failure = pendingResult.await() as ClerkResult.Failure
    assertTrue(failure.throwable is SSOCancellationException)
    assertFalse(hasPendingSso())
    coVerify(exactly = 0) { signUpApi.createSignUp(any()) }
  }

  @Test
  fun `bare callback without the flow state is dropped`() = runTest {
    every { auth.currentSignIn } returns createdSignIn()
    RedirectState.remember(AUTHORIZATION_URL, STATE)

    val pendingResult =
      async(start = CoroutineStart.UNDISPATCHED) {
        SSOService.authenticateWithPreparedRedirect(AUTHORIZATION_URL)
      }

    val outcome = RedirectCoordinator.dispatch(Uri.parse(CALLBACK_URL))

    assertEquals(CallbackOutcome.Ignored, outcome)
    assertFalse(pendingResult.isCompleted)
    assertTrue(hasPendingSso())
    coVerify(exactly = 0) { signInApi.fetchSignIn(any(), any()) }
    coVerify(exactly = 0) { signUpApi.createSignUp(any()) }

    RedirectCoordinator.cancelPending()
    assertTrue(pendingResult.await() is ClerkResult.Failure)
  }

  @Test
  fun `provider error callback cancels without reloading the sign in`() = runTest {
    every { auth.currentSignIn } returns createdSignIn()
    RedirectState.remember(AUTHORIZATION_URL, STATE)

    val pendingResult =
      async(start = CoroutineStart.UNDISPATCHED) {
        SSOService.authenticateWithPreparedRedirect(AUTHORIZATION_URL)
      }

    RedirectCoordinator.dispatch(
      Uri.parse("$CALLBACK_URL?error=access_denied&${RedirectState.QUERY_PARAMETER}=$STATE")
    )

    val failure = pendingResult.await() as ClerkResult.Failure
    assertTrue(failure.throwable is SSOCancellationException)
    coVerify(exactly = 0) { signInApi.fetchSignIn(any(), any()) }
    coVerify(exactly = 0) { signUpApi.createSignUp(any()) }
  }

  @Test
  fun `bare callback completes with the external account error when transfer is not allowed`() =
    runTest {
      val transferableSignIn =
        SignIn(
          id = SIGN_IN_ID,
          status = SignIn.Status.NEEDS_FIRST_FACTOR,
          firstFactorVerification = Verification(status = Verification.Status.TRANSFERABLE),
        )
      every { auth.currentSignIn } returns createdSignIn()
      coEvery { signInApi.fetchSignIn(SIGN_IN_ID, null) } returns
        ClerkResult.success(transferableSignIn)
      RedirectState.remember(AUTHORIZATION_URL, STATE)

      val pendingResult =
        async(start = CoroutineStart.UNDISPATCHED) {
          SSOService.authenticateWithPreparedRedirect(AUTHORIZATION_URL, transferable = false)
        }

      RedirectCoordinator.dispatch(bareCallback(STATE))

      val failure = pendingResult.await() as ClerkResult.Failure
      assertEquals(ClerkResult.Failure.ErrorType.API, failure.errorType)
      assertEquals("external_account_not_found", failure.error?.errors?.single()?.code)
      assertFalse(hasPendingSso())
      coVerify(exactly = 0) { signUpApi.createSignUp(any()) }
    }

  @Test
  fun `bare callback returns the reload failure instead of cancelling`() = runTest {
    val cause = IOException("offline")
    every { auth.currentSignIn } returns createdSignIn()
    coEvery { signInApi.fetchSignIn(SIGN_IN_ID, null) } returns ClerkResult.unknownFailure(cause)
    RedirectState.remember(AUTHORIZATION_URL, STATE)

    val pendingResult =
      async(start = CoroutineStart.UNDISPATCHED) {
        SSOService.authenticateWithPreparedRedirect(AUTHORIZATION_URL)
      }

    RedirectCoordinator.dispatch(bareCallback(STATE))

    val failure = pendingResult.await() as ClerkResult.Failure
    assertSame(cause, failure.throwable)
    assertFalse(hasPendingSso())
    coVerify(exactly = 0) { signUpApi.createSignUp(any()) }
  }

  @Test
  fun `bare sign up callback transfers to sign in when the reloaded sign up is transferable`() =
    runTest {
      val createdSignUp =
        testSignUp(
          verifications =
            mapOf(
              "external_account" to
                Verification(externalVerificationRedirectUrl = AUTHORIZATION_URL)
            )
        )
      val transferableSignUp =
        testSignUp(
          verifications =
            mapOf("external_account" to Verification(status = Verification.Status.TRANSFERABLE))
        )
      val transferredSignIn = SignIn(id = SIGN_IN_ID, status = SignIn.Status.COMPLETE)
      val transferParams = slot<Map<String, String>>()
      val createParams = slot<Map<String, String>>()
      coEvery { signUpApi.createSignUp(capture(createParams)) } returns
        ClerkResult.success(createdSignUp)
      coEvery { signUpApi.fetchSignUp(SIGN_UP_ID, null) } returns
        ClerkResult.success(transferableSignUp)
      coEvery { signInApi.createSignIn(capture(transferParams)) } returns
        ClerkResult.success(transferredSignIn)

      val pendingResult =
        async(start = CoroutineStart.UNDISPATCHED) {
          SSOService.authenticateSignUpWithRedirect(
            strategy = "oauth_google",
            redirectUrl = REDIRECT_URL,
          )
        }

      RedirectCoordinator.dispatch(bareCallback(redirectStateOf(createParams.captured)))

      val result = (pendingResult.await() as ClerkResult.Success).value
      assertSame(transferredSignIn, result.signIn)
      assertNull(result.signUp)
      assertEquals("true", transferParams.captured["transfer"])
      assertFalse(hasPendingSso())
      assertNull(RedirectState.expectedFor(AUTHORIZATION_URL))
      coVerify(exactly = 1) { signUpApi.fetchSignUp(SIGN_UP_ID, null) }
    }

  private fun bareCallback(state: String): Uri =
    Uri.parse("$CALLBACK_URL?${RedirectState.QUERY_PARAMETER}=$state")

  private fun createdSignIn() =
    SignIn(
      id = SIGN_IN_ID,
      status = SignIn.Status.NEEDS_FIRST_FACTOR,
      firstFactorVerification = Verification(externalVerificationRedirectUrl = AUTHORIZATION_URL),
    )

  private fun testSignUp(
    status: SignUp.Status = SignUp.Status.MISSING_REQUIREMENTS,
    verifications: Map<String, Verification?> = emptyMap(),
  ) =
    SignUp(
      id = SIGN_UP_ID,
      status = status,
      requiredFields = emptyList(),
      optionalFields = emptyList(),
      missingFields = emptyList(),
      unverifiedFields = emptyList(),
      verifications = verifications,
      passwordEnabled = false,
    )

  private fun apiError(code: String) =
    ClerkErrorResponse(errors = listOf(Error(code = code, longMessage = "$code message")))

  private companion object {
    const val SIGN_IN_ID = "sign_in_123"
    const val SIGN_UP_ID = "sign_up_123"
    const val NONCE = "nonce_123"
    const val STATE = "state_123"
    const val REDIRECT_URL = "clerk://com.example.app.callback"
    const val CALLBACK_URL = REDIRECT_URL
    const val AUTHORIZATION_URL = "https://accounts.example.com/oauth/authorize"
  }
}
