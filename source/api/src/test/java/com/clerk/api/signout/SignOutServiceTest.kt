package com.clerk.api.signout

import android.content.Context
import com.clerk.api.Clerk
import com.clerk.api.network.ClerkApi
import com.clerk.api.network.api.ClientApi
import com.clerk.api.network.api.SessionApi
import com.clerk.api.network.middleware.ManualClientSyncRequest
import com.clerk.api.network.middleware.incoming.ClientSyncingMiddleware
import com.clerk.api.network.model.client.Client
import com.clerk.api.network.model.environment.DisplayConfig
import com.clerk.api.network.model.environment.Environment
import com.clerk.api.network.model.environment.UserSettings
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.error.Error
import com.clerk.api.network.model.token.TokenResource
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.restorecredentials.RestoreCredentialManager
import com.clerk.api.restorecredentials.RestoreCredentialManagerImpl
import com.clerk.api.restorecredentials.RestoreCredentialStore
import com.clerk.api.restorecredentials.RestoreCredentials
import com.clerk.api.restorecredentials.RestorePasskey
import com.clerk.api.session.Session
import com.clerk.api.session.SessionTokenFetcher
import com.clerk.api.session.SessionTokensCache
import com.clerk.api.session.fetchToken
import com.clerk.api.state.ClientStateStore
import com.clerk.api.storage.StorageHelper
import com.clerk.api.storage.StorageKey
import com.clerk.api.user.User
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.runs
import io.mockk.unmockkAll
import java.io.IOException
import java.lang.ref.WeakReference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.yield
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
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class SignOutServiceTest {
  private val testDispatcher = StandardTestDispatcher()
  private lateinit var context: Context
  private lateinit var mockClient: Client
  private lateinit var mockEnvironment: Environment
  private lateinit var mockSession: Session
  private lateinit var mockUser: User
  private lateinit var mockSessionApi: SessionApi
  private lateinit var mockClientApi: ClientApi

  @OptIn(ExperimentalCoroutinesApi::class)
  @Before
  fun setup() {
    Dispatchers.setMain(testDispatcher)
    context = RuntimeEnvironment.getApplication()

    StorageHelper.initialize(context)
    StorageHelper.reset(context)

    mockClient = mockk()
    mockEnvironment = mockk()
    mockSession = mockk(relaxed = true)
    mockUser = mockk(relaxed = true)
    mockSessionApi = mockk()
    mockClientApi = mockk()

    mockkObject(ClerkApi)
    every { ClerkApi.session } returns mockSessionApi
    every { ClerkApi.client } returns mockClientApi

    val mockDisplayConfig = mockk<DisplayConfig>()
    val mockUserSettings = mockk<UserSettings>()
    every { mockEnvironment.displayConfig } returns mockDisplayConfig
    every { mockEnvironment.userSettings } returns mockUserSettings
    every { mockDisplayConfig.logoImageUrl } returns ""
    every { mockDisplayConfig.applicationName } returns ""
    every { mockUserSettings.social } returns emptyMap()
    every { mockEnvironment.passkeyIsEnabled } returns false
    every { mockEnvironment.mfaIsEnabled } returns false
    every { mockEnvironment.mfaAuthenticatorAppIsEnabled } returns false
    every { mockEnvironment.passwordIsEnabled } returns false
    every { mockEnvironment.usernameIsEnabled } returns false
    every { mockEnvironment.firstNameIsEnabled } returns false
    every { mockEnvironment.lastNameIsEnabled } returns false
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @After
  fun tearDown() {
    Dispatchers.resetMain()
    unmockkAll()
    Clerk.applicationContext = null
    RestoreCredentials.credentialManager = RestoreCredentialManagerImpl()
    StorageHelper.reset(context)
    SessionTokenFetcher.shared.reset()
    SessionTokenFetcher.shared.clearSignedOutSessions()
    Clerk.environment = null
    Clerk.stateStore.reset()
  }

  private fun setupActiveSession() {
    val activeSessionId = "test_session_id"
    every { mockClient.lastActiveSessionId } returns activeSessionId
    every { mockClient.sessions } returns listOf(mockSession)
    every { mockClient.activeSessions() } returns listOf(mockSession)
    every { mockClient.signIn } returns null
    every { mockClient.signUp } returns null
    every { mockClient.id } returns "test_client_id"
    every { mockClient.updatedAt } returns null
    every { mockSession.id } returns activeSessionId
    every { mockSession.user } returns mockUser

    Clerk.updateClient(mockClient)
    Clerk.environment = mockEnvironment
  }

  @Test
  fun `signOut keeps the device token and the client after the server signs out`() = runTest {
    setupActiveSession()
    StorageHelper.saveValue(StorageKey.DEVICE_TOKEN, "test_device_token")
    coEvery { mockSessionApi.deleteSessions(any()) } coAnswers
      {
        firstArg<ManualClientSyncRequest>()
          .recordResponse(requestDeviceToken = "test_device_token", responseDeviceToken = null)
        ClerkResult.success(Client(id = "test_client_id"))
      }
    coEvery { mockClientApi.getSkippingClientId(any(), any()) } returns
      ClerkResult.success(Client(id = "new_client_id"))

    val result = SignOutService.signOut()

    assertTrue("Sign-out should succeed", result is ClerkResult.Success)
    assertEquals("test_device_token", StorageHelper.loadValue(StorageKey.DEVICE_TOKEN))
    assertEquals("test_client_id", Clerk.client.id)
    assertNull("Session should be cleared", Clerk.session)
    assertNull("User should be cleared", Clerk.user)
    assertFalse("isSignedIn should be false", Clerk.isSignedIn)
  }

  @Test
  fun `a response sent before the sign-out does not restore the session when it lands afterwards`() =
    runTest {
      val signedInClient = clientWithSession(clientId = "client_a", sessionId = "sess_a")
      Clerk.updateClient(signedInClient)
      Clerk.environment = mockEnvironment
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
      ClientSyncingMiddleware(json = ClerkApi.json)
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
      setupActiveSession()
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
      setupActiveSession()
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
      setupActiveSession()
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

  private fun shareClientFromAnotherApp() {
    Clerk.updateClient(clientWithSession(clientId = "client_b", sessionId = "sess_b"))
    StorageHelper.saveValue(StorageKey.DEVICE_TOKEN, "device_token_b")
  }

  @Test
  fun `signOut drops the device token and the client when the server refuses the sign-out`() =
    runTest {
      setupActiveSession()
      StorageHelper.saveValue(StorageKey.DEVICE_TOKEN, "test_device_token")
      coEvery { mockSessionApi.deleteSessions(any()) } returns
        ClerkResult.httpFailure(code = 500, error = ClerkErrorResponse(errors = emptyList()))
      coEvery { mockClientApi.getSkippingClientId(any(), any()) } answers
        {
          arg<ManualClientSyncRequest?>(1)?.recordResponse(null, null)
          ClerkResult.success(Client(id = "new_client_id"))
        }

      val result = SignOutService.signOut()

      assertTrue("Sign-out should return failure", result is ClerkResult.Failure)
      assertNull(StorageHelper.loadValue(StorageKey.DEVICE_TOKEN))
      assertEquals("new_client_id", Clerk.client.id)
      assertFalse("isSignedIn should be false", Clerk.isSignedIn)
    }

  @Test
  fun `signOut clears device token even when server sign-out fails`() = runTest {
    setupActiveSession()
    StorageHelper.saveValue(StorageKey.DEVICE_TOKEN, "test_device_token")

    coEvery { mockSessionApi.deleteSessions(any()) } throws Exception("Network error")
    coEvery { mockClientApi.getSkippingClientId(any(), any()) } returns
      ClerkResult.success(Client())

    assertTrue(StorageHelper.loadValue(StorageKey.DEVICE_TOKEN) != null)

    val result = SignOutService.signOut()

    assertTrue("Sign-out should return failure", result is ClerkResult.Failure)
    assertNull(
      "Device token should still be deleted on failure",
      StorageHelper.loadValue(StorageKey.DEVICE_TOKEN),
    )
    assertNull("Session should be cleared on failure", Clerk.session)
    assertNull("User should be cleared on failure", Clerk.user)
    assertFalse("isSignedIn should be false on failure", Clerk.isSignedIn)
  }

  @Test
  fun `signOut returns the server failure as it was`() = runTest {
    setupActiveSession()
    val serverFailure =
      ClerkResult.httpFailure(
        code = 401,
        error =
          ClerkErrorResponse(errors = listOf(Error(message = "Signed out", code = "unauthorized"))),
      )
    coEvery { mockSessionApi.deleteSessions(any()) } returns serverFailure
    coEvery { mockClientApi.getSkippingClientId(any(), any()) } returns
      ClerkResult.success(Client())

    val result = SignOutService.signOut()

    assertSame(serverFailure, result)
  }

  @Test
  fun `signOut keeps the exception that interrupted the server sign-out`() = runTest {
    setupActiveSession()
    val exception = IOException("Network error")
    coEvery { mockSessionApi.deleteSessions(any()) } throws exception
    coEvery { mockClientApi.getSkippingClientId(any(), any()) } returns
      ClerkResult.success(Client())

    val result = SignOutService.signOut()

    assertSame(exception, (result as ClerkResult.Failure).throwable)
  }

  @Test
  fun `signOut clears restore credential even when server sign-out fails`() = runTest {
    setupActiveSession()
    mockkObject(RestoreCredentials)
    coEvery { RestoreCredentials.clearSilently() } just runs
    coEvery { mockSessionApi.deleteSessions(any()) } throws Exception("Network error")
    coEvery { mockClientApi.getSkippingClientId(any(), any()) } returns
      ClerkResult.success(Client())

    SignOutService.signOut()

    coVerify(exactly = 1) { RestoreCredentials.clearSilently() }
  }

  @Test
  fun `signOut forgets the device restore credential but keeps its passkey for cleanup`() =
    runTest {
      setupActiveSession()
      Clerk.applicationContext = WeakReference(context)
      val credentialManager = mockk<RestoreCredentialManager>()
      coEvery { credentialManager.clearCredentialState(any(), any()) } just runs
      RestoreCredentials.credentialManager = credentialManager
      val createdPasskey = RestorePasskey(userId = "user_1", passkeyId = "passkey_1")
      RestoreCredentialStore.reset()
      RestoreCredentialStore.update {
        it.copy(deviceKeyUserId = "user_1", createdPasskey = createdPasskey)
      }
      coEvery { mockSessionApi.deleteSessions(any()) } returns ClerkResult.success(Client())
      coEvery { mockClientApi.getSkippingClientId(any(), any()) } returns
        ClerkResult.success(Client())

      SignOutService.signOut()

      val state = RestoreCredentialStore.read()
      assertNull(state.deviceKeyUserId)
      assertEquals(createdPasskey, state.createdPasskey)
      RestoreCredentialStore.reset()
    }

  @Test
  fun `signOut clears cached session tokens`() = runTest {
    setupActiveSession()
    SessionTokensCache.setToken("test_session_id-organization-", TokenResource(jwt = "jwt"))
    coEvery { mockSessionApi.deleteSessions(any()) } returns ClerkResult.success(Client())
    coEvery { mockClientApi.getSkippingClientId(any(), any()) } returns
      ClerkResult.success(Client())

    SignOutService.signOut()

    assertEquals(0, SessionTokensCache.size)
  }

  @Test
  fun `signOut refuses tokens for a session the caller kept`() = runTest {
    setupActiveSession()
    coEvery { mockSessionApi.deleteSessions(any()) } coAnswers
      {
        firstArg<ManualClientSyncRequest>().recordResponse(null, null)
        ClerkResult.success(Client())
      }
    coEvery { mockClientApi.getSkippingClientId(any(), any()) } returns
      ClerkResult.success(Client())

    SignOutService.signOut()
    val result = mockSession.fetchToken()

    val failure = result as ClerkResult.Failure
    assertEquals(
      SessionTokenFetcher.TOKEN_REQUEST_SUPERSEDED_ERROR_CODE,
      failure.error?.errors?.firstOrNull()?.code,
    )
    coVerify(exactly = 0) { mockSessionApi.tokens(any()) }
  }

  @Test
  fun `signOut fences the held session before the client is cleared`() = runTest {
    setupActiveSession()
    coEvery { mockSessionApi.deleteSessions(any()) } throws IOException("Network error")
    coEvery { mockClientApi.getSkippingClientId(any(), any()) } returns
      ClerkResult.success(Client())
    val store = Clerk.stateStore
    val original = store.listener
    var resultAtClear: ClerkResult<TokenResource, ClerkErrorResponse>? = null
    store.listener =
      object : ClientStateStore.Listener {
        override fun onClientCommittedAfterWriteLock(commit: ClientStateStore.ClientCommit) {
          if (commit.client.sessions.isEmpty() && resultAtClear == null) {
            resultAtClear = runBlocking { mockSession.fetchToken() }
          }
          original?.onClientCommittedAfterWriteLock(commit)
        }
      }

    try {
      SignOutService.signOut()
    } finally {
      store.listener = original
    }

    val failure = resultAtClear as ClerkResult.Failure
    assertEquals(
      SessionTokenFetcher.TOKEN_REQUEST_SUPERSEDED_ERROR_CODE,
      failure.error?.errors?.firstOrNull()?.code,
    )
    coVerify(exactly = 0) { mockSessionApi.tokens(any()) }
  }

  @Test
  fun `signOut refuses tokens for a session added while the server sign-out was in flight`() =
    runTest {
      setupActiveSession()
      val lateSession = mockk<Session>(relaxed = true)
      every { lateSession.id } returns "late_session_id"
      every { lateSession.status } returns Session.SessionStatus.ACTIVE
      coEvery { mockSessionApi.deleteSessions(any()) } coAnswers
        {
          Clerk.updateClient(Client(sessions = listOf(lateSession)))
          firstArg<ManualClientSyncRequest>()
            .recordResponse(requestDeviceToken = null, responseDeviceToken = null)
          ClerkResult.success(Client())
        }
      coEvery { mockClientApi.getSkippingClientId(any(), any()) } returns
        ClerkResult.success(Client())

      SignOutService.signOut()
      val result = lateSession.fetchToken()

      val failure = result as ClerkResult.Failure
      assertEquals(
        SessionTokenFetcher.TOKEN_REQUEST_SUPERSEDED_ERROR_CODE,
        failure.error?.errors?.firstOrNull()?.code,
      )
      coVerify(exactly = 0) { mockSessionApi.tokens(any()) }
    }

  @Test
  fun `signOut refuses tokens for a session added while credentials were being cleared`() =
    runTest {
      setupActiveSession()
      val lateSession = mockk<Session>(relaxed = true)
      every { lateSession.id } returns "late_session_id"
      every { lateSession.status } returns Session.SessionStatus.ACTIVE
      mockkObject(RestoreCredentials)
      coEvery { RestoreCredentials.clearSilently() } coAnswers
        {
          Clerk.updateClient(Client(sessions = listOf(lateSession)))
        }
      coEvery { mockSessionApi.deleteSessions(any()) } throws IOException("Network error")
      coEvery { mockClientApi.getSkippingClientId(any(), any()) } returns
        ClerkResult.success(Client())

      SignOutService.signOut()
      val result = lateSession.fetchToken()

      val failure = result as ClerkResult.Failure
      assertEquals(
        SessionTokenFetcher.TOKEN_REQUEST_SUPERSEDED_ERROR_CODE,
        failure.error?.errors?.firstOrNull()?.code,
      )
      coVerify(exactly = 0) { mockSessionApi.tokens(any()) }
    }

  @Test
  fun `signOut refuses tokens once the server result has removed the session`() = runTest {
    setupActiveSession()
    every { mockEnvironment.authConfig } returns mockk(relaxed = true)
    coEvery { mockSessionApi.deleteSessions(any()) } coAnswers
      {
        arg<ManualClientSyncRequest?>(0)?.recordResponse(null, null)
        ClerkResult.success(Client())
      }
    coEvery { mockSessionApi.tokens(any()) } returns ClerkResult.success(TokenResource(jwt = "jwt"))
    coEvery { mockClientApi.getSkippingClientId(any(), any()) } returns
      ClerkResult.success(Client())
    mockkObject(RestoreCredentials)
    var resultDuringCleanup: ClerkResult<TokenResource, ClerkErrorResponse>? = null
    coEvery { RestoreCredentials.clearSilently() } coAnswers
      {
        resultDuringCleanup = mockSession.fetchToken()
      }

    SignOutService.signOut()

    val failure = resultDuringCleanup as ClerkResult.Failure
    assertEquals(
      SessionTokenFetcher.TOKEN_REQUEST_SUPERSEDED_ERROR_CODE,
      failure.error?.errors?.firstOrNull()?.code,
    )
    coVerify(exactly = 0) { mockSessionApi.tokens(any()) }
  }

  @Test
  fun `signOut clears cached session tokens even when server sign-out fails`() = runTest {
    setupActiveSession()
    SessionTokensCache.setToken("test_session_id-organization-", TokenResource(jwt = "jwt"))
    coEvery { mockSessionApi.deleteSessions(any()) } throws Exception("Network error")
    coEvery { mockClientApi.getSkippingClientId(any(), any()) } returns
      ClerkResult.success(Client())

    SignOutService.signOut()

    assertEquals(0, SessionTokensCache.size)
  }

  @Test
  fun `signOut succeeds when no session exists`() = runTest {
    val emptyClient = mockk<Client>()
    every { emptyClient.lastActiveSessionId } returns null
    every { emptyClient.sessions } returns emptyList()
    every { emptyClient.activeSessions() } returns emptyList()
    every { emptyClient.signIn } returns null
    every { emptyClient.signUp } returns null
    every { emptyClient.id } returns null
    every { emptyClient.updatedAt } returns null
    Clerk.updateClient(emptyClient)
    Clerk.environment = mockEnvironment

    coEvery { mockSessionApi.deleteSessions(any()) } returns ClerkResult.success(Client())
    coEvery { mockClientApi.getSkippingClientId(any(), any()) } returns
      ClerkResult.success(Client())

    val result = SignOutService.signOut()

    assertTrue("Sign-out should succeed with no session", result is ClerkResult.Success)
  }

  @Test
  fun `signOut clears local state before any client has loaded`() = runTest {
    mockkObject(Clerk)
    every { Clerk.clientOrNull } returns null
    StorageHelper.saveValue(StorageKey.DEVICE_TOKEN, "test_device_token")
    coEvery { mockSessionApi.deleteSessions(any()) } throws IOException("Network error")
    coEvery { mockClientApi.getSkippingClientId(any(), any()) } returns
      ClerkResult.success(Client())

    val result = SignOutService.signOut()

    assertTrue(result is ClerkResult.Failure)
    assertNull(StorageHelper.loadValue(StorageKey.DEVICE_TOKEN))
  }

  @Test
  fun `signOut refreshes client after local sign-out cleanup`() = runTest {
    setupActiveSession()
    StorageHelper.saveValue(StorageKey.DEVICE_TOKEN, "test_device_token")
    coEvery { mockSessionApi.deleteSessions(any()) } throws IOException("Network error")
    var deviceTokenAtRefresh: String? = "not-refreshed"
    var sessionAtRefresh: Session? = mockSession
    val refreshedClient = Client(id = "refreshed_client_id")
    coEvery { mockClientApi.getSkippingClientId(any(), any()) } answers
      {
        arg<ManualClientSyncRequest?>(1)?.recordResponse(null, null)
        deviceTokenAtRefresh = StorageHelper.loadValue(StorageKey.DEVICE_TOKEN)
        sessionAtRefresh = Clerk.session
        ClerkResult.success(refreshedClient)
      }

    val result = SignOutService.signOut()

    assertTrue("Sign-out should return failure", result is ClerkResult.Failure)
    coVerify(exactly = 1) { mockClientApi.getSkippingClientId(any(), any()) }
    assertNull("Device token should be cleared before the refresh", deviceTokenAtRefresh)
    assertNull("Session should be cleared before the refresh", sessionAtRefresh)
    assertEquals("refreshed_client_id", Clerk.client.id)
  }

  @Test
  fun `signOut tolerates client refresh failure`() = runTest {
    setupActiveSession()
    coEvery { mockSessionApi.deleteSessions(any()) } throws IOException("Network error")
    coEvery { mockClientApi.getSkippingClientId(any(), any()) } throws Exception("Refresh failed")

    val result = SignOutService.signOut()

    assertTrue("Sign-out should return the server failure", result is ClerkResult.Failure)
    coVerify(exactly = 1) { mockClientApi.getSkippingClientId(any(), any()) }
    assertNull("Session should still be cleared", Clerk.session)
    assertNull("User should still be cleared", Clerk.user)
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun `cancelling signOut propagates cancellation and still clears local state`() = runTest {
    setupActiveSession()
    StorageHelper.saveValue(StorageKey.DEVICE_TOKEN, "test_device_token")
    Clerk.applicationContext = WeakReference(context)
    var restoreCredentialCleared = false
    val credentialManager = mockk<RestoreCredentialManager>()
    coEvery { credentialManager.clearCredentialState(any(), any()) } coAnswers
      {
        yield()
        restoreCredentialCleared = true
      }
    RestoreCredentials.credentialManager = credentialManager
    coEvery { mockSessionApi.deleteSessions(any()) } coAnswers { awaitCancellation() }
    coEvery { mockClientApi.getSkippingClientId(any(), any()) } returns
      ClerkResult.success(Client())

    var result: ClerkResult<Unit, ClerkErrorResponse>? = null
    val job = launch { result = SignOutService.signOut() }
    runCurrent()
    job.cancelAndJoin()

    assertNull("Cancelled sign-out should not return a result", result)
    assertTrue("Restore credential should be cleared", restoreCredentialCleared)
    assertNull("Device token should be deleted", StorageHelper.loadValue(StorageKey.DEVICE_TOKEN))
    assertNull("Session should be cleared", Clerk.session)
    assertFalse("isSignedIn should be false", Clerk.isSignedIn)
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test
  fun `cancelling signOut during client refresh propagates cancellation`() = runTest {
    setupActiveSession()
    coEvery { mockSessionApi.deleteSessions(any()) } throws IOException("Network error")
    coEvery { mockClientApi.getSkippingClientId(any(), any()) } coAnswers { awaitCancellation() }

    var result: ClerkResult<Unit, ClerkErrorResponse>? = null
    val job = launch { result = SignOutService.signOut() }
    runCurrent()
    job.cancelAndJoin()

    assertNull("Cancelled sign-out should not return a result", result)
    assertNull("Session should be cleared", Clerk.session)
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
