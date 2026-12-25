package com.clerk.api.hostedauth

import android.content.Context
import android.net.Uri
import com.clerk.api.Clerk
import com.clerk.api.auth.HostedAuthMode
import com.clerk.api.network.ClerkApi
import com.clerk.api.network.api.ClientApi
import com.clerk.api.network.middleware.ManualClientSyncRequest
import com.clerk.api.network.middleware.ResponseGuard
import com.clerk.api.network.middleware.outgoing.INTERNAL_HEADER_TRUE
import com.clerk.api.network.model.client.Client
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.error.Error as ClerkError
import com.clerk.api.network.model.hostedauth.HostedAuthResource
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.redirect.CallbackOutcome
import com.clerk.api.redirect.PendingRedirect
import com.clerk.api.redirect.ReceiverDelivery
import com.clerk.api.redirect.RedirectCoordinator
import com.clerk.api.session.Session
import com.clerk.api.state.ClientStateStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.coVerifyOrder
import io.mockk.every
import io.mockk.justRun
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import io.mockk.verify
import java.lang.ref.WeakReference
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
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
class HostedAuthServiceTest {
  private val clientApi = mockk<ClientApi>()

  @Before
  fun setup() {
    mockkObject(Clerk)
    every { Clerk.applicationContext } returns WeakReference(mockk<Context>(relaxed = true))
    every { Clerk.isClientResponseCurrent(any(), any()) } returns true
    justRun { Clerk.updateClient(any()) }
    mockkObject(ClerkApi)
    every { ClerkApi.client } returns clientApi
  }

  @After
  fun tearDown() {
    RedirectCoordinator.resetForTests()
    unmockkAll()
    Clerk.stateStore.reset()
  }

  @Test
  fun secondFlowSupersedesTheFirst() = runBlocking {
    val capturedState = stubCreateHostedAuth()
    val first = startInBackground()
    withTimeout(TIMEOUT_MS) { capturedState.await() }

    val second = startInBackground()

    val firstResult = withTimeout(TIMEOUT_MS) { first.await() } as ClerkResult.Failure
    assertTrue(firstResult.throwable is HostedAuthCancellationException)
    assertEquals(HOSTED_AUTH_CANCELLED_BY_NEW_FLOW, firstResult.throwable?.message)
    assertTrue((RedirectCoordinator.current() is PendingRedirect.HostedAuth))

    RedirectCoordinator.cancelPending()
    assertTrue(withTimeout(TIMEOUT_MS) { second.await() } is ClerkResult.Failure)
  }

  @Test
  fun cancelWhileBrowserOpenFailsTheFlow() = runBlocking {
    val capturedState = stubCreateHostedAuth()
    val start = startInBackground()
    withTimeout(TIMEOUT_MS) { capturedState.await() }

    RedirectCoordinator.cancelPending()

    val result = withTimeout(TIMEOUT_MS) { start.await() }
    assertTrue(result is ClerkResult.Failure)
    assertTrue((result as ClerkResult.Failure).throwable is HostedAuthCancellationException)
    assertFalse((RedirectCoordinator.current() is PendingRedirect.HostedAuth))
  }

  @Test
  fun cancelBeforeLaunchSkipsTheBrowser() = runBlocking {
    val appContext = mockk<Context>(relaxed = true)
    every { Clerk.applicationContext } returns WeakReference(appContext)
    coEvery { clientApi.createHostedAuth(any(), any(), any(), any(), any(), any(), any()) } answers
      {
        RedirectCoordinator.cancelPending()
        ClerkResult.success(
          HostedAuthResource(objectType = "hosted_auth", url = "https://portal.dev/start")
        )
      }

    val result = HostedAuthService.start(mode = null, redirectUrl = REDIRECT_URL)

    assertTrue(result is ClerkResult.Failure)
    assertTrue((result as ClerkResult.Failure).throwable is HostedAuthCancellationException)
    verify(exactly = 0) { appContext.startActivity(any()) }
  }

  @Test
  fun startRejectsHttpRedirectUrlsBeforeCreatingHostedAuth() = runBlocking {
    val result = HostedAuthService.start(mode = null, redirectUrl = "https://example.com/callback")

    assertTrue(result is ClerkResult.Failure)
    val message = (result as ClerkResult.Failure).throwable?.message.orEmpty()
    assertTrue(message.contains("custom-scheme"))
    coVerify(exactly = 0) {
      clientApi.createHostedAuth(any(), any(), any(), any(), any(), any(), any())
    }
  }

  @Test
  fun startRefreshesClientBeforeRetryingSignedOutCreate() = runBlocking {
    val refreshedClient = Client(id = "client_new")
    stubClientRefresh(ClerkResult.success(refreshedClient))
    val secondRequestStarted = CompletableDeferred<Unit>()
    coEvery {
      clientApi.createHostedAuth(any(), any(), any(), any(), any(), any(), any())
    } returns
      signedOutFailure() coAndThen
      {
        secondRequestStarted.complete(Unit)
        ClerkResult.success(
          HostedAuthResource(objectType = "hosted_auth", url = "https://portal.dev/start")
        )
      }

    val start = startInBackground()
    withTimeout(TIMEOUT_MS) { secondRequestStarted.await() }

    coVerifyOrder {
      clientApi.createHostedAuth(any(), any(), any(), any(), any(), any(), any())
      clientApi.getSkippingClientId(INTERNAL_HEADER_TRUE, any())
      Clerk.updateClientIfUnchangedSince(
        any(),
        match<ClerkResult.Success<Client>> { it.value == refreshedClient },
      )
      clientApi.createHostedAuth(any(), any(), any(), any(), any(), any(), any())
    }

    RedirectCoordinator.cancelPending()
    assertTrue(withTimeout(TIMEOUT_MS) { start.await() } is ClerkResult.Failure)
  }

  @Test
  fun startRetriesWithoutApplyingStaleRefreshedClient() = runBlocking {
    stubClientRefresh(ClerkResult.success(Client(id = "client_new")))
    every { Clerk.isClientResponseCurrent(any(), any()) } returns false
    coEvery {
      clientApi.createHostedAuth(any(), any(), any(), any(), any(), any(), any())
    } returns signedOutFailure()

    HostedAuthService.start(mode = null, redirectUrl = REDIRECT_URL)

    coVerify(exactly = 2) {
      clientApi.createHostedAuth(any(), any(), any(), any(), any(), any(), any())
    }
    verify(exactly = 0) { Clerk.updateClient(any()) }
    verify(exactly = 0) {
      Clerk.updateClientIfUnchangedSince(any(), any<ClerkResult.Success<Client>>())
    }
  }

  @Test
  fun startDoesNotRetrySignedOutCreateAfterFlowIsCancelledDuringRefresh() = runBlocking {
    coEvery { clientApi.getSkippingClientId(any(), any()) } coAnswers
      {
        RedirectCoordinator.cancelPending()
        ClerkResult.success(Client(id = "client_new"))
      }
    coEvery {
      clientApi.createHostedAuth(any(), any(), any(), any(), any(), any(), any())
    } returns signedOutFailure()

    val result = HostedAuthService.start(mode = null, redirectUrl = REDIRECT_URL)

    assertTrue(result is ClerkResult.Failure)
    coVerify(exactly = 1) {
      clientApi.createHostedAuth(any(), any(), any(), any(), any(), any(), any())
    }
  }

  @Test
  fun startReturnsSignedOutFailureWithoutRetryWhenClientRefreshFails() = runBlocking {
    stubClientRefresh(
      ClerkResult.httpFailure(code = 500, error = ClerkErrorResponse(errors = emptyList()))
    )
    val failure = signedOutFailure()
    coEvery {
      clientApi.createHostedAuth(any(), any(), any(), any(), any(), any(), any())
    } returns failure

    val result = HostedAuthService.start(mode = null, redirectUrl = REDIRECT_URL)

    assertSame(failure, result)
    coVerify(exactly = 1) {
      clientApi.createHostedAuth(any(), any(), any(), any(), any(), any(), any())
    }
    verify(exactly = 0) { Clerk.updateClient(any()) }
  }

  @Test
  fun startRetriesCreateOnceAfterUnauthorizedWithSameRequest() = runBlocking {
    stubClientRefresh(ClerkResult.success(Client(id = "client_new")))
    val requests = CopyOnWriteArrayList<HostedAuthCreateRequest>()
    val secondRequestStarted = CompletableDeferred<Unit>()
    coEvery {
      clientApi.createHostedAuth(any(), any(), any(), any(), any(), any(), any())
    } coAnswers
      {
        requests +=
          HostedAuthCreateRequest(
            redirectUrl = firstArg(),
            codeChallenge = secondArg(),
            state = thirdArg(),
            mode = arg(3),
            skipClientId = arg(4),
            responseGuard = arg(6),
          )
        if (requests.size == 1) {
          signedOutFailure()
        } else {
          secondRequestStarted.complete(Unit)
          ClerkResult.success(
            HostedAuthResource(objectType = "hosted_auth", url = "https://portal.dev/start")
          )
        }
      }

    val start = startInBackground(mode = HostedAuthMode.SIGN_UP)
    withTimeout(TIMEOUT_MS) { secondRequestStarted.await() }

    assertEquals(2, requests.size)
    assertEquals(requests.first().redirectUrl, requests.last().redirectUrl)
    assertEquals(requests.first().codeChallenge, requests.last().codeChallenge)
    assertEquals(requests.first().state, requests.last().state)
    assertEquals(requests.first().mode, requests.last().mode)
    assertEquals(null, requests.first().skipClientId)
    assertEquals(INTERNAL_HEADER_TRUE, requests.last().skipClientId)
    assertSame(requests.first().responseGuard, requests.last().responseGuard)

    RedirectCoordinator.cancelPending()
    assertTrue(withTimeout(TIMEOUT_MS) { start.await() } is ClerkResult.Failure)
  }

  @Test
  fun startRetriesCreateAtMostOnce() = runBlocking {
    stubClientRefresh(ClerkResult.success(Client(id = "client_new")))
    val secondFailure = signedOutFailure()
    coEvery {
      clientApi.createHostedAuth(any(), any(), any(), any(), any(), any(), any())
    } returnsMany
      listOf(
        signedOutFailure(),
        secondFailure,
      )

    val result = HostedAuthService.start(mode = null, redirectUrl = REDIRECT_URL)

    assertSame(secondFailure, result)
    coVerify(exactly = 2) {
      clientApi.createHostedAuth(any(), any(), any(), any(), any(), any(), any())
    }
    coVerify(exactly = 1) { clientApi.getSkippingClientId(any(), any()) }
  }

  @Test
  fun startDoesNotRetryCreateAfterNonUnauthorizedFailure() = runBlocking {
    val failure =
      ClerkResult.httpFailure<ClerkErrorResponse>(
        code = 409,
        error = ClerkErrorResponse(errors = emptyList()),
      )
    coEvery {
      clientApi.createHostedAuth(any(), any(), any(), any(), any(), any(), any())
    } returns failure

    val result = HostedAuthService.start(mode = null, redirectUrl = REDIRECT_URL)

    assertSame(failure, result)
    coVerify(exactly = 1) {
      clientApi.createHostedAuth(any(), any(), any(), any(), any(), any(), any())
    }
  }

  @Test
  fun startDoesNotRetryCreateAfterUnrelatedUnauthorizedFailure() = runBlocking {
    val failure =
      ClerkResult.httpFailure(
        code = 401,
        error = ClerkErrorResponse(errors = listOf(ClerkError(code = "authentication_invalid"))),
      )
    coEvery {
      clientApi.createHostedAuth(any(), any(), any(), any(), any(), any(), any())
    } returns failure

    val result = HostedAuthService.start(mode = null, redirectUrl = REDIRECT_URL)

    assertSame(failure, result)
    coVerify(exactly = 1) {
      clientApi.createHostedAuth(any(), any(), any(), any(), any(), any(), any())
    }
  }

  @Test
  fun completeDoesNotRetryRedemptionAfterUnauthorized() = runBlocking {
    val capturedState = stubCreateHostedAuth()
    coEvery { clientApi.redeemHostedAuth(any(), any(), any(), any(), any()) } returns
      ClerkResult.httpFailure(code = 401, error = ClerkErrorResponse(errors = emptyList()))
    val start = startInBackground()
    val callbackUri = legitimateCallback(withTimeout(TIMEOUT_MS) { capturedState.await() })

    val result = withTimeout(TIMEOUT_MS) { completeCallback(callbackUri) }

    assertTrue(result is ClerkResult.Failure)
    coVerify(exactly = 1) { clientApi.redeemHostedAuth(any(), any(), any(), any(), any()) }
    assertTrue(withTimeout(TIMEOUT_MS) { start.await() } is ClerkResult.Failure)
  }

  @Test
  fun concurrentCompleteCallsRedeemExactlyOnce() = runBlocking {
    val capturedState = stubCreateHostedAuth()
    val redeemCalls = AtomicInteger(0)
    val redeemGate = CompletableDeferred<Unit>()
    coEvery { clientApi.redeemHostedAuth(any(), any(), any(), any(), any()) } coAnswers
      {
        redeemCalls.incrementAndGet()
        redeemGate.await()
        arg<ManualClientSyncRequest>(3).recordResponse(null, null)
        redeemedResponse(redeemedClient())
      }
    val start = startInBackground()
    val callbackUri = legitimateCallback(withTimeout(TIMEOUT_MS) { capturedState.await() })

    val firstComplete = async(Dispatchers.Default) { completeCallback(callbackUri) }
    waitUntil { redeemCalls.get() == 1 }
    // UNDISPATCHED runs the duplicate delivery up to its first suspension point while the
    // original completion still holds the redemption gate, guaranteeing true concurrency.
    val secondComplete =
      async(start = CoroutineStart.UNDISPATCHED) { completeCallback(callbackUri) }
    redeemGate.complete(Unit)

    val results =
      withTimeout(TIMEOUT_MS) {
        listOf(firstComplete.await(), secondComplete.await(), start.await())
      }
    results.forEach { result ->
      assertTrue(result is ClerkResult.Success)
      assertEquals(SESSION_ID, (result as ClerkResult.Success).value.id)
    }
    assertEquals(1, redeemCalls.get())
  }

  @Test
  fun forgedCallbackDoesNotCompletePendingFlow() = runBlocking {
    val capturedState = stubCreateHostedAuth()
    stubRedeemHostedAuth(redeemedClient())
    val start = startInBackground()
    val state = withTimeout(TIMEOUT_MS) { capturedState.await() }

    val forgedUri =
      Uri.parse(
        "$REDIRECT_URL?state=forged&rotating_token_nonce=nonce_forged&created_session_id=sess_forged"
      )
    assertEquals(ReceiverDelivery.DROP, RedirectCoordinator.receiverDelivery(forgedUri))
    assertEquals(
      ReceiverDelivery.FORWARD,
      RedirectCoordinator.receiverDelivery(legitimateCallback(state)),
    )
    assertEquals(CallbackOutcome.Ignored, RedirectCoordinator.dispatch(forgedUri))
    assertTrue(RedirectCoordinator.current() is PendingRedirect.HostedAuth)
    assertFalse(start.isCompleted)

    val legitimateResult = withTimeout(TIMEOUT_MS) { completeCallback(legitimateCallback(state)) }

    assertTrue(legitimateResult is ClerkResult.Success)
    assertEquals(SESSION_ID, (legitimateResult as ClerkResult.Success).value.id)
    val startResult = withTimeout(TIMEOUT_MS) { start.await() }
    assertEquals(SESSION_ID, (startResult as ClerkResult.Success).value.id)
  }

  @Test
  fun completeAppliesRedeemedClientLocally() = runBlocking {
    val capturedState = stubCreateHostedAuth()
    val client = redeemedClient()
    stubRedeemHostedAuth(client)
    val start = startInBackground()
    val callbackUri = legitimateCallback(withTimeout(TIMEOUT_MS) { capturedState.await() })

    val result = withTimeout(TIMEOUT_MS) { completeCallback(callbackUri) }

    assertTrue(result is ClerkResult.Success)
    assertEquals(client.id, Clerk.stateStore.client?.id)
    assertEquals(SESSION_ID, Clerk.stateStore.sessionFlow.value?.id)
    withTimeout(TIMEOUT_MS) { start.await() }
    Unit
  }

  @Test
  fun completeKeepsRedeemedSessionWhenAnOlderClientResponseLandsAfterwards() = runBlocking {
    val capturedState = stubCreateHostedAuth()
    val olderOrder = Clerk.stateStore.observeResponse(REDEEM_SERVER_DATE_MILLIS - 1_000L)
    stubRedeemHostedAuth(redeemedClient())
    val start = startInBackground()
    val callbackUri = legitimateCallback(withTimeout(TIMEOUT_MS) { capturedState.await() })

    val result = withTimeout(TIMEOUT_MS) { completeCallback(callbackUri) }
    assertTrue(result is ClerkResult.Success)

    val applied = Clerk.stateStore.applyClientResponse(Client(id = "client_123"), olderOrder)

    assertFalse(applied)
    assertEquals(SESSION_ID, Clerk.stateStore.sessionFlow.value?.id)
    withTimeout(TIMEOUT_MS) { start.await() }
    Unit
  }

  @Test
  fun completeAppliesClientButFailsWhenCreatedSessionIsMissing() = runBlocking {
    val capturedState = stubCreateHostedAuth()
    val clientWithoutSession = Client(id = "client_123", sessions = emptyList())
    stubRedeemHostedAuth(clientWithoutSession)
    val start = startInBackground()
    val callbackUri = legitimateCallback(withTimeout(TIMEOUT_MS) { capturedState.await() })

    val result = withTimeout(TIMEOUT_MS) { completeCallback(callbackUri) }

    assertTrue(result is ClerkResult.Failure)
    val message = (result as ClerkResult.Failure).throwable?.message.orEmpty()
    assertTrue(message.contains("did not include the created session"))
    assertEquals(clientWithoutSession.id, Clerk.stateStore.client?.id)
    assertTrue(withTimeout(TIMEOUT_MS) { start.await() } is ClerkResult.Failure)
  }

  @Test
  fun completeRejectsStaleRedeemedClient() = runBlocking {
    val capturedState = stubCreateHostedAuth()
    val client = redeemedClient()
    every { Clerk.isClientResponseCurrent(any(), any()) } returns false
    stubRedeemHostedAuth(client)
    val start = startInBackground()
    val callbackUri = legitimateCallback(withTimeout(TIMEOUT_MS) { capturedState.await() })

    val result = withTimeout(TIMEOUT_MS) { completeCallback(callbackUri) }

    assertTrue(result is ClerkResult.Failure)
    val message = (result as ClerkResult.Failure).throwable?.message.orEmpty()
    assertTrue(message.contains("no longer current"))
    assertNull(Clerk.stateStore.sessionFlow.value)
    assertTrue(withTimeout(TIMEOUT_MS) { start.await() } is ClerkResult.Failure)
  }

  private suspend fun completeCallback(uri: Uri): ClerkResult<Session, ClerkErrorResponse> {
    val pending = RedirectCoordinator.current() as PendingRedirect.HostedAuth
    RedirectCoordinator.dispatch(uri)
    return pending.result.await()
  }

  private fun stubCreateHostedAuth(): CompletableDeferred<String> {
    val capturedState = CompletableDeferred<String>()
    coEvery {
      clientApi.createHostedAuth(any(), any(), any(), any(), any(), any(), any())
    } answers
      {
        capturedState.complete(thirdArg())
        ClerkResult.success(
          HostedAuthResource(objectType = "hosted_auth", url = "https://portal.dev/start")
        )
      }
    return capturedState
  }

  private fun stubClientRefresh(result: ClerkResult<Client, ClerkErrorResponse>) {
    coEvery { clientApi.getSkippingClientId(any(), any()) } coAnswers
      {
        arg<ManualClientSyncRequest?>(1)?.recordResponse(null, null)
        result
      }
  }

  private fun signedOutFailure(): ClerkResult.Failure<ClerkErrorResponse> =
    ClerkResult.httpFailure(
      code = 401,
      error = ClerkErrorResponse(errors = listOf(ClerkError(code = "signed_out"))),
    )

  private fun stubRedeemHostedAuth(client: Client) {
    coEvery { clientApi.redeemHostedAuth(any(), any(), any(), any(), any()) } coAnswers
      {
        arg<ManualClientSyncRequest>(3).recordResponse(null, null)
        redeemedResponse(client)
      }
  }

  private fun redeemedResponse(client: Client): ClerkResult.Success<Client> =
    ClerkResult.success(client)
      .withTags(
        mapOf(
          Response::class to
            orderedResponse(Clerk.stateStore.observeResponse(REDEEM_SERVER_DATE_MILLIS))
        )
      )

  private fun orderedResponse(order: ClientStateStore.ResponseOrder?): Response =
    Response.Builder()
      .request(
        Request.Builder()
          .url("https://api.clerk.com/v1/client/hosted_auth/redeem")
          .tag(ClientStateStore.ResponseOrder::class.java, order)
          .build()
      )
      .protocol(Protocol.HTTP_1_1)
      .code(200)
      .message("OK")
      .build()

  @Test
  fun startCancelledBeforeLaunchFreesTheRedirectSlot() = runBlocking {
    val createStarted = CompletableDeferred<Unit>()
    coEvery {
      clientApi.createHostedAuth(any(), any(), any(), any(), any(), any(), any())
    } coAnswers
      {
        createStarted.complete(Unit)
        CompletableDeferred<ClerkResult<HostedAuthResource, ClerkErrorResponse>>().await()
      }

    val start = startInBackground()
    withTimeout(TIMEOUT_MS) { createStarted.await() }
    assertTrue(RedirectCoordinator.hasPendingRedirect.value)

    start.cancel()
    start.join()

    assertFalse(RedirectCoordinator.hasPendingRedirect.value)
    assertEquals(null, RedirectCoordinator.current())
  }

  private fun CoroutineScope.startInBackground(
    mode: HostedAuthMode? = null
  ): Deferred<ClerkResult<Session, ClerkErrorResponse>> =
    async(Dispatchers.Default) { HostedAuthService.start(mode = mode, redirectUrl = REDIRECT_URL) }

  private fun legitimateCallback(state: String): Uri =
    Uri.parse(
      "$REDIRECT_URL?state=$state&rotating_token_nonce=nonce_123&created_session_id=$SESSION_ID"
    )

  private fun redeemedClient(): Client =
    Client(
      id = "client_123",
      sessions = listOf(session(SESSION_ID)),
      lastActiveSessionId = SESSION_ID,
    )

  private fun session(id: String): Session =
    Session(
      id = id,
      expireAt = 10_000L,
      lastActiveAt = 1_000L,
      createdAt = 1_000L,
      updatedAt = 1_000L,
    )

  private data class HostedAuthCreateRequest(
    val redirectUrl: String,
    val codeChallenge: String,
    val state: String,
    val mode: String?,
    val skipClientId: String?,
    val responseGuard: ResponseGuard,
  )

  private suspend fun waitUntil(condition: () -> Boolean) {
    withTimeout(TIMEOUT_MS) {
      while (!condition()) {
        delay(POLL_INTERVAL_MS)
      }
    }
  }

  private companion object {
    const val REDIRECT_URL = "clerk://com.example.app.callback"
    const val SESSION_ID = "sess_123"
    const val REDEEM_SERVER_DATE_MILLIS = 1_783_965_600_000L
    const val TIMEOUT_MS = 5_000L
    const val POLL_INTERVAL_MS = 10L
  }
}
