package com.clerk.api.signout

import android.content.Context
import com.clerk.api.Clerk
import com.clerk.api.dpop.ServerClock
import com.clerk.api.network.ClerkApi
import com.clerk.api.network.api.ClientApi
import com.clerk.api.network.api.SessionApi
import com.clerk.api.network.middleware.ManualClientSyncRequest
import com.clerk.api.network.middleware.incoming.ClientSyncingMiddleware
import com.clerk.api.network.model.client.Client
import com.clerk.api.network.model.environment.Environment
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.restorecredentials.RestoreCredentials
import com.clerk.api.session.Session
import com.clerk.api.session.SessionTokenFetcher
import com.clerk.api.state.ClientStateStore
import com.clerk.api.storage.StorageHelper
import com.clerk.api.storage.StorageKey
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import java.io.IOException
import kotlin.time.Clock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SignOutConcurrentClientChangeTest {
  private val testDispatcher = StandardTestDispatcher()
  private lateinit var context: Context
  private lateinit var mockSessionApi: SessionApi
  private lateinit var mockClientApi: ClientApi

  @OptIn(ExperimentalCoroutinesApi::class)
  @Before
  fun setup() {
    Dispatchers.setMain(testDispatcher)
    context = RuntimeEnvironment.getApplication()
    StorageHelper.initialize(context)
    StorageHelper.reset(context)
    mockSessionApi = mockk()
    mockClientApi = mockk()
    mockkObject(ClerkApi)
    every { ClerkApi.session } returns mockSessionApi
    every { ClerkApi.client } returns mockClientApi
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @After
  fun tearDown() {
    Dispatchers.resetMain()
    unmockkAll()
    StorageHelper.reset(context)
    SessionTokenFetcher.shared.reset()
    SessionTokenFetcher.shared.clearSignedOutSessions()
    Clerk.environment = null
    Clerk.stateStore.reset()
  }

  private fun signInOnClientA(): Client {
    val client = clientWithSession(clientId = "client_a", sessionId = "sess_a")
    Clerk.updateClient(client)
    Clerk.environment = mockk<Environment>(relaxed = true)
    return client
  }

  @Test
  fun `a response sent before the sign-out does not restore the session when it lands afterwards`() =
    runTest {
      val signedInClient = signInOnClientA()
      StorageHelper.saveValue(StorageKey.DEVICE_TOKEN, "device_token_a")
      coEvery { mockSessionApi.deleteSessions(any()) } coAnswers
        {
          firstArg<ManualClientSyncRequest>()
            .recordResponse(requestDeviceToken = "device_token_a", responseDeviceToken = null)
          ClerkResult.success(Client(id = "client_a"))
            .withTags(
              mapOf(
                Response::class to
                  orderedResponse(
                    Clerk.stateStore.observeResponse(serverDateMillis = 1_783_965_600_000)
                  )
              )
            )
        }

      SignOutService.signOut()
      assertEquals("device_token_a", StorageHelper.loadValue(StorageKey.DEVICE_TOKEN))
      ClientSyncingMiddleware(json = ClerkApi.json, serverClock = ServerClock(Clock.System))
        .intercept(
          chainFor(
            piggybackedClientResponse(
              client = signedInClient,
              deviceToken = "device_token_a",
              date = "Mon, 13 Jul 2026 18:00:00 GMT",
            )
          )
        )

      assertNull("The signed-out session should stay signed out", Clerk.session)
      assertEquals(emptyList<Session>(), Clerk.client.sessions)
    }

  @Test
  fun `signOut keeps the client and device token another app shared while credentials were being cleared`() =
    runTest {
      signInOnClientA()
      StorageHelper.saveValue(StorageKey.DEVICE_TOKEN, "device_token_a")
      val sharedClient = clientWithSession(clientId = "client_b", sessionId = "sess_b")
      mockkObject(RestoreCredentials)
      coEvery { RestoreCredentials.clearSilently() } coAnswers
        {
          Clerk.updateClient(sharedClient)
          StorageHelper.saveValue(StorageKey.DEVICE_TOKEN, "device_token_b")
        }
      coEvery { mockSessionApi.deleteSessions(any()) } coAnswers
        {
          firstArg<ManualClientSyncRequest>()
            .recordResponse(requestDeviceToken = "device_token_a", responseDeviceToken = null)
          ClerkResult.success(Client(id = "client_a"))
        }

      SignOutService.signOut()

      assertEquals("device_token_b", StorageHelper.loadValue(StorageKey.DEVICE_TOKEN))
      assertEquals("client_b", Clerk.client.id)
      assertEquals("sess_b", Clerk.session?.id)
    }

  @Test
  fun `signOut keeps the client and device token another app shared while the server signed out`() =
    runTest {
      signInOnClientA()
      StorageHelper.saveValue(StorageKey.DEVICE_TOKEN, "device_token_a")
      coEvery { mockSessionApi.deleteSessions(any()) } coAnswers
        {
          shareClientFromAnotherApp()
          firstArg<ManualClientSyncRequest>()
            .recordResponse(requestDeviceToken = "device_token_a", responseDeviceToken = null)
          ClerkResult.success(Client(id = "client_a"))
        }

      val result = SignOutService.signOut()

      assertTrue("Sign-out should succeed", result is ClerkResult.Success)
      assertEquals("device_token_b", StorageHelper.loadValue(StorageKey.DEVICE_TOKEN))
      assertEquals("client_b", Clerk.client.id)
      assertEquals("sess_b", Clerk.session?.id)
      coVerify(exactly = 0) { mockClientApi.getSkippingClientId(any(), any()) }
    }

  @Test
  fun `a failed signOut keeps the client and device token another app shared during the request`() =
    runTest {
      signInOnClientA()
      StorageHelper.saveValue(StorageKey.DEVICE_TOKEN, "device_token_a")
      coEvery { mockSessionApi.deleteSessions(any()) } coAnswers
        {
          shareClientFromAnotherApp()
          throw IOException("Network error")
        }

      val result = SignOutService.signOut()

      assertTrue("Sign-out should return failure", result is ClerkResult.Failure)
      assertEquals("device_token_b", StorageHelper.loadValue(StorageKey.DEVICE_TOKEN))
      assertEquals("client_b", Clerk.client.id)
      assertEquals("sess_b", Clerk.session?.id)
      coVerify(exactly = 0) { mockClientApi.getSkippingClientId(any(), any()) }
    }

  @Test
  fun `a failed signOut keeps the client another app shared after the device token was cleared`() =
    runTest {
      signInOnClientA()
      StorageHelper.saveValue(StorageKey.DEVICE_TOKEN, "device_token_a")
      coEvery { mockSessionApi.deleteSessions(any()) } throws IOException("Network error")
      StorageHelper.valueChangeListener = { key, _, value ->
        if (key == StorageKey.DEVICE_TOKEN && value == null) shareClientFromAnotherApp()
      }

      val result = SignOutService.signOut()

      assertTrue("Sign-out should return failure", result is ClerkResult.Failure)
      assertEquals("device_token_b", StorageHelper.loadValue(StorageKey.DEVICE_TOKEN))
      assertEquals("client_b", Clerk.client.id)
      assertEquals("sess_b", Clerk.session?.id)
      coVerify(exactly = 0) { mockClientApi.getSkippingClientId(any(), any()) }
    }

  @Test
  fun `a failed signOut started before any client loaded clears the client that loads meanwhile`() =
    runTest {
      Clerk.environment = mockk<Environment>(relaxed = true)
      StorageHelper.saveValue(StorageKey.DEVICE_TOKEN, "device_token_a")
      coEvery { mockSessionApi.deleteSessions(any()) } coAnswers
        {
          Clerk.updateClient(clientWithSession(clientId = "client_a", sessionId = "sess_a"))
          throw IOException("Network error")
        }
      coEvery { mockClientApi.getSkippingClientId(any(), any()) } returns
        ClerkResult.success(Client(id = "new_client_id"))

      val result = SignOutService.signOut()

      assertTrue("Sign-out should return failure", result is ClerkResult.Failure)
      assertNull(StorageHelper.loadValue(StorageKey.DEVICE_TOKEN))
      assertFalse("isSignedIn should be false", Clerk.isSignedIn)
    }

  @Test
  fun `a failed signOut drops the device token its own response rotated`() = runTest {
    signInOnClientA()
    StorageHelper.saveValue(StorageKey.DEVICE_TOKEN, "device_token_a")
    coEvery { mockSessionApi.deleteSessions(any()) } coAnswers
      {
        StorageHelper.saveValue(StorageKey.DEVICE_TOKEN, "device_token_a2")
        firstArg<ManualClientSyncRequest>()
          .recordResponse(
            requestDeviceToken = "device_token_a",
            responseDeviceToken = "device_token_a2",
          )
        ClerkResult.httpFailure(code = 500, error = ClerkErrorResponse(errors = emptyList()))
      }
    coEvery { mockClientApi.getSkippingClientId(any(), any()) } returns
      ClerkResult.success(Client(id = "new_client_id"))

    val result = SignOutService.signOut()

    assertTrue("Sign-out should return failure", result is ClerkResult.Failure)
    assertNull(StorageHelper.loadValue(StorageKey.DEVICE_TOKEN))
    assertFalse("isSignedIn should be false", Clerk.isSignedIn)
  }

  @Test
  fun `signOut does not drop the refresh another app started while the server signed out`() =
    runTest {
      signInOnClientA()
      StorageHelper.saveValue(StorageKey.DEVICE_TOKEN, "device_token_a")
      var revisionAtRefreshStart = -1L
      coEvery { mockSessionApi.deleteSessions(any()) } coAnswers
        {
          StorageHelper.saveValue(StorageKey.DEVICE_TOKEN, "device_token_b")
          Clerk.updateClient(Client())
          revisionAtRefreshStart = Clerk.stateStore.revision
          firstArg<ManualClientSyncRequest>()
            .recordResponse(requestDeviceToken = "device_token_a", responseDeviceToken = null)
          ClerkResult.success(Client(id = "client_a"))
        }

      SignOutService.signOut()
      val refreshApplied =
        Clerk.stateStore.applyClientIfUnchangedSince(
          expectedRevision = revisionAtRefreshStart,
          client = clientWithSession(clientId = "client_b", sessionId = "sess_b"),
        )

      assertTrue("The other app's refresh should apply", refreshApplied)
      assertEquals("sess_b", Clerk.session?.id)
    }

  private fun shareClientFromAnotherApp() {
    Clerk.updateClient(clientWithSession(clientId = "client_b", sessionId = "sess_b"))
    StorageHelper.saveValue(StorageKey.DEVICE_TOKEN, "device_token_b")
  }

  private fun clientWithSession(clientId: String, sessionId: String): Client =
    Client(
      id = clientId,
      sessions =
        listOf(
          Session(
            id = sessionId,
            status = Session.SessionStatus.ACTIVE,
            expireAt = Long.MAX_VALUE,
            lastActiveAt = 1_000,
            createdAt = 1_000,
            updatedAt = 1_000,
          )
        ),
      lastActiveSessionId = sessionId,
    )

  private fun orderedResponse(order: ClientStateStore.ResponseOrder?): Response =
    Response.Builder()
      .request(
        Request.Builder()
          .url("https://api.clerk.com/v1/client/sessions")
          .tag(ClientStateStore.ResponseOrder::class.java, order)
          .build()
      )
      .protocol(Protocol.HTTP_1_1)
      .code(200)
      .message("OK")
      .build()

  private fun piggybackedClientResponse(
    client: Client,
    deviceToken: String,
    date: String,
  ): Response =
    Response.Builder()
      .request(
        Request.Builder()
          .url("https://api.clerk.com/v1/client/sessions/${client.lastActiveSessionId}/touch")
          .post("".toRequestBody("application/x-www-form-urlencoded".toMediaType()))
          .header("Authorization", deviceToken)
          .build()
      )
      .protocol(Protocol.HTTP_1_1)
      .code(200)
      .message("OK")
      .header("Date", date)
      .body(
        """{"response": {"object": "session"}, "client": ${ClerkApi.json.encodeToString(Client.serializer(), client)}}"""
          .toResponseBody("application/json".toMediaType())
      )
      .build()

  private fun chainFor(response: Response): Interceptor.Chain {
    val chain = mockk<Interceptor.Chain>()
    every { chain.request() } returns response.request
    every { chain.proceed(response.request) } returns response
    return chain
  }
}
