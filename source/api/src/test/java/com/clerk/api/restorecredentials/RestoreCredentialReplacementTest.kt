package com.clerk.api.restorecredentials

import android.content.Context
import androidx.credentials.CreateRestoreCredentialRequest
import androidx.credentials.CreateRestoreCredentialResponse
import androidx.credentials.GetCredentialResponse
import androidx.credentials.RestoreCredential
import com.clerk.api.Clerk
import com.clerk.api.network.ClerkApi
import com.clerk.api.network.api.SignInApi
import com.clerk.api.network.api.UserApi
import com.clerk.api.network.model.deleted.DeletedObject
import com.clerk.api.network.model.verification.Verification
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.passkeys.Passkey
import com.clerk.api.session.Session
import com.clerk.api.signin.SignIn
import com.clerk.api.user.User
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkAll
import java.io.File
import java.io.IOException
import java.lang.ref.WeakReference
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** How a device replaces its restore credential once Clerk stops the passkey it signs in with. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class RestoreCredentialReplacementTest {

  private lateinit var context: Context
  private lateinit var credentialManager: RestoreCredentialManager
  private lateinit var userApi: UserApi
  private lateinit var signInApi: SignInApi
  private lateinit var session: Session

  @Before
  fun setup() {
    context = RuntimeEnvironment.getApplication()
    credentialManager = mockk()
    userApi = mockk()
    signInApi = mockk()
    session =
      Session(
        id = "session_1",
        status = Session.SessionStatus.ACTIVE,
        expireAt = 0,
        lastActiveAt = 0,
        createdAt = 0,
        updatedAt = 0,
      )

    Clerk.stateStore.reset()
    mockkObject(Clerk)
    every { Clerk.applicationContext } returns WeakReference(context)
    every { Clerk.passkeyFirstFactorIsEnabled } returns true
    every { Clerk.activeSession } returns session
    every { Clerk.session } returns session
    every { Clerk.user } returns mockk<User>(relaxed = true)
    every { Clerk.locale } returns MutableStateFlow(null)
    every { Clerk.clientInitialized } returns false

    mockkObject(ClerkApi)
    every { ClerkApi.user } returns userApi
    every { ClerkApi.signIn } returns signInApi
    coEvery { userApi.updatePasskey(any(), any(), any()) } returns
      ClerkResult.success(preparedPasskey())
    coEvery { userApi.deletePasskey(any(), any()) } returns ClerkResult.success(DeletedObject())

    RestoreCredentials.credentialManager = credentialManager
    RestoreCredentialStore.reset()
  }

  @After
  fun tearDown() {
    RestoreCredentialStore.reset()
    RestoreCredentialStore.directory = { context.noBackupFilesDir }
    unmockkAll()
    Clerk.stateStore.reset()
    RestoreCredentials.credentialManager = RestoreCredentialManagerImpl()
  }

  @Test
  fun `createIfMissing replaces the restore credential once its passkey leaves the account`() =
    runTest {
      signedInAs("user_1")
      stubSuccessfulCreate()
      RestoreCredentials.createIfMissing()

      signedInAs("user_1", passkeys = emptyList())
      coEvery { userApi.getUser(any(), any()) } returns
        ClerkResult.success(userWith("user_1", emptyList()))
      val result = RestoreCredentials.createIfMissing()

      assertTrue(result is ClerkResult.Success)
      coVerify(exactly = 2) { userApi.createPasskey(any(), any()) }
      coVerify(exactly = 0) { userApi.deletePasskey(any(), any()) }
      val state = RestoreCredentialStore.read()
      assertEquals("user_1", state.deviceKeyUserId)
      assertEquals("passkey_2", state.deviceKeyPasskeyId)
      assertEquals(RestorePasskey(userId = "user_1", passkeyId = "passkey_2"), state.createdPasskey)
    }

  @Test
  fun `a failed replacement of a revoked restore credential is tried again`() = runTest {
    signedInAs("user_1")
    stubSuccessfulCreate()
    RestoreCredentials.createIfMissing()

    signedInAs("user_1", passkeys = emptyList())
    coEvery { userApi.getUser(any(), any()) } returns
      ClerkResult.success(userWith("user_1", emptyList()))
    coEvery { userApi.createPasskey(any(), any()) } returns
      ClerkResult.unknownFailure(IOException("offline"))
    val failed = RestoreCredentials.createIfMissing()
    coEvery { userApi.createPasskey(any(), any()) } returns
      ClerkResult.success(preparedPasskey("passkey_2"))
    val retried = RestoreCredentials.createIfMissing()

    assertTrue(failed is ClerkResult.Failure)
    assertTrue(retried is ClerkResult.Success)
    coVerify(exactly = 3) { userApi.createPasskey(any(), any()) }
    assertEquals("passkey_2", RestoreCredentialStore.read().deviceKeyPasskeyId)
  }

  @Test
  fun `createIfMissing keeps the restore credential when only the user in memory lacks it`() =
    runTest {
      signedInAs("user_1")
      stubSuccessfulCreate()
      RestoreCredentials.createIfMissing()

      signedInAs("user_1", passkeys = emptyList())
      coEvery { userApi.getUser(any(), any()) } returns
        ClerkResult.success(userWith("user_1", listOf(preparedPasskey("passkey_1"))))
      val result = RestoreCredentials.createIfMissing()

      assertTrue(result is ClerkResult.Success)
      coVerify(exactly = 1) { userApi.createPasskey(any(), any()) }
      assertEquals("passkey_1", RestoreCredentialStore.read().deviceKeyPasskeyId)
    }

  @Test
  fun `createIfMissing keeps the restore credential when it cannot check the account`() = runTest {
    signedInAs("user_1")
    stubSuccessfulCreate()
    RestoreCredentials.createIfMissing()

    signedInAs("user_1", passkeys = emptyList())
    coEvery { userApi.getUser(any(), any()) } returns
      ClerkResult.unknownFailure(IOException("offline"))
    val result = RestoreCredentials.createIfMissing()

    assertTrue(result is ClerkResult.Failure)
    coVerify(exactly = 1) { userApi.createPasskey(any(), any()) }
    assertEquals("passkey_1", RestoreCredentialStore.read().deviceKeyPasskeyId)
  }

  @Test
  fun `a restored device replaces its restore credential once that passkey is revoked`() = runTest {
    signedOut()
    stubRestoreCredential()
    coEvery { signInApi.attemptFirstFactor("sign_in_1", any()) } returns
      ClerkResult.success(
        SignIn(
          id = "sign_in_1",
          status = SignIn.Status.COMPLETE,
          createdSessionId = "session_restored",
        )
      )
    stubSuccessfulCreate()
    val restoreKey = restorePasskey("passkey_restore", lastUsedAt = 2_000)
    val otherPasskey = preparedPasskey("passkey_phone", lastUsedAt = 1_000)

    RestoreCredentials.signInOnFirstLaunch()
    signedInAs(
      "user_1",
      sessionId = "session_restored",
      passkeys = listOf(otherPasskey, restoreKey),
    )
    RestoreCredentials.createIfMissing()

    assertEquals("passkey_restore", RestoreCredentialStore.read().deviceKeyPasskeyId)
    coVerify(exactly = 0) { userApi.createPasskey(any(), any()) }

    signedInAs("user_1", sessionId = "session_restored", passkeys = listOf(otherPasskey))
    coEvery { userApi.getUser(any(), any()) } returns
      ClerkResult.success(userWith("user_1", listOf(otherPasskey)))
    RestoreCredentials.createIfMissing()

    coVerify(exactly = 1) { userApi.createPasskey(any(), any()) }
    coVerify(exactly = 0) { userApi.deletePasskey(any(), any()) }
    assertEquals("passkey_1", RestoreCredentialStore.read().deviceKeyPasskeyId)
  }

  @Test
  fun `a restored device does not mistake a second-factor passkey for its restore credential`() =
    runTest {
      signInWithRestoreCredential()
      stubSuccessfulCreate()
      val restoreKey = restorePasskey("passkey_restore", lastUsedAt = 1_000)
      val secondFactor = preparedPasskey("passkey_mfa", lastUsedAt = 2_000)

      signedInAs(
        "user_1",
        sessionId = "session_restored",
        passkeys = listOf(secondFactor, restoreKey),
      )
      RestoreCredentials.createIfMissing()

      assertEquals("passkey_restore", RestoreCredentialStore.read().deviceKeyPasskeyId)
    }

  @Test
  fun `a restored device identifies its restore credential once the user shows it was used`() =
    runTest {
      signInWithRestoreCredential()
      stubSuccessfulCreate()

      signedInAs(
        "user_1",
        sessionId = "session_restored",
        passkeys = listOf(restorePasskey("passkey_restore", lastUsedAt = null)),
      )
      RestoreCredentials.createIfMissing()

      val unresolved = RestoreCredentialStore.read()
      assertEquals("user_1", unresolved.deviceKeyUserId)
      assertNull(unresolved.deviceKeyPasskeyId)
      assertEquals("session_restored", unresolved.restoredSessionId)

      signedInAs(
        "user_1",
        sessionId = "session_restored",
        passkeys = listOf(restorePasskey("passkey_restore", lastUsedAt = 1_000)),
      )
      RestoreCredentials.createIfMissing()

      val resolved = RestoreCredentialStore.read()
      assertEquals("passkey_restore", resolved.deviceKeyPasskeyId)
      assertNull(resolved.restoredSessionId)
      coVerify(exactly = 0) { userApi.createPasskey(any(), any()) }
    }

  @Test
  fun `createIfMissing keeps the restore credential when the account check answers for another user`() =
    runTest {
      signedInAs("user_1")
      stubSuccessfulCreate()
      RestoreCredentials.createIfMissing()

      signedInAs("user_1", passkeys = emptyList())
      coEvery { userApi.getUser(any(), any()) } returns
        ClerkResult.success(userWith("user_2", emptyList()))
      val result = RestoreCredentials.createIfMissing()

      assertTrue(result is ClerkResult.Failure)
      coVerify(exactly = 1) { userApi.createPasskey(any(), any()) }
      assertEquals("passkey_1", RestoreCredentialStore.read().deviceKeyPasskeyId)
    }

  @Test
  fun `a signed-in device replaces its restore credential once Clerk stops it`() = runTest {
    signedInAs("user_1")
    stubSuccessfulCreate()
    RestoreCredentials.createIfMissing()
    val userFlow = MutableStateFlow<User?>(userWith("user_1", listOf(preparedPasskey("passkey_1"))))
    every { Clerk.userFlow } returns userFlow
    coEvery { userApi.getUser(any(), any()) } returns
      ClerkResult.success(userWith("user_1", emptyList()))

    val watcher =
      backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
        RestoreCredentials.replaceDeviceKeyWhenItStops()
      }
    coVerify(exactly = 0) { userApi.getUser(any(), any()) }

    // A sign-out on another phone stops the key; this device only sees its user refresh.
    signedInAs("user_1", passkeys = emptyList())
    userFlow.value = userWith("user_1", emptyList())
    runCurrent()
    watcher.cancel()

    coVerify(exactly = 2) { userApi.createPasskey(any(), any()) }
    assertEquals("passkey_2", RestoreCredentialStore.read().deviceKeyPasskeyId)
  }

  @Test
  fun `the restore credential watcher never creates one for a user without it`() = runTest {
    signedInAs("user_1", passkeys = emptyList())
    stubSuccessfulCreate()
    every { Clerk.userFlow } returns MutableStateFlow(userWith("user_1", emptyList()))

    val watcher =
      backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
        RestoreCredentials.replaceDeviceKeyWhenItStops()
      }
    runCurrent()
    watcher.cancel()

    coVerify(exactly = 0) { userApi.createPasskey(any(), any()) }
    coVerify(exactly = 0) { userApi.getUser(any(), any()) }
  }

  @Test
  fun `the restore credential watcher checks again after the account check fails`() = runTest {
    signedInAs("user_1")
    stubSuccessfulCreate()
    RestoreCredentials.createIfMissing()
    val userFlow = MutableStateFlow<User?>(userWith("user_1", listOf(preparedPasskey("passkey_1"))))
    every { Clerk.userFlow } returns userFlow
    coEvery { userApi.getUser(any(), any()) } returns
      ClerkResult.unknownFailure(IOException("offline"))
    val watcher = startWatcher()

    signedInAs("user_1", passkeys = emptyList())
    userFlow.value = userWith("user_1", emptyList())
    runCurrent()
    coVerify(exactly = 1) { userApi.getUser(any(), any()) }

    coEvery { userApi.getUser(any(), any()) } returns
      ClerkResult.success(userWith("user_1", emptyList()))
    advanceTimeBy(RestoreCredentials.DEVICE_KEY_CHECK_DELAYS[1] + 1.seconds)
    watcher.cancel()

    coVerify(exactly = 2) { userApi.createPasskey(any(), any()) }
    assertEquals("passkey_2", RestoreCredentialStore.read().deviceKeyPasskeyId)
  }

  @Test
  fun `a failed background replacement keeps the device marked and is tried again`() = runTest {
    signedInAs("user_1")
    stubSuccessfulCreate()
    RestoreCredentials.createIfMissing()
    val userFlow = MutableStateFlow<User?>(userWith("user_1", listOf(preparedPasskey("passkey_1"))))
    every { Clerk.userFlow } returns userFlow
    coEvery { userApi.getUser(any(), any()) } returns
      ClerkResult.success(userWith("user_1", emptyList()))
    coEvery { userApi.createPasskey(any(), any()) } returns
      ClerkResult.unknownFailure(IOException("offline"))
    val watcher = startWatcher()

    signedInAs("user_1", passkeys = emptyList())
    userFlow.value = userWith("user_1", emptyList())
    runCurrent()
    val afterFailure = RestoreCredentialStore.read()
    assertEquals("user_1", afterFailure.deviceKeyUserId)
    assertEquals("passkey_1", afterFailure.deviceKeyPasskeyId)

    coEvery { userApi.createPasskey(any(), any()) } returns
      ClerkResult.success(preparedPasskey("passkey_2"))
    advanceTimeBy(RestoreCredentials.DEVICE_KEY_CHECK_DELAYS[1] + 1.seconds)
    watcher.cancel()

    assertEquals("passkey_2", RestoreCredentialStore.read().deviceKeyPasskeyId)
  }

  @Test
  fun `a replacement is not made for a user who signed in while the account was checked`() =
    runTest {
      signedInAs("user_1")
      stubSuccessfulCreate()
      RestoreCredentials.createIfMissing()

      signedInAs("user_1", passkeys = emptyList())
      coEvery { userApi.getUser(any(), any()) } answers
        {
          signedInAs("user_2", sessionId = "session_2", passkeys = emptyList())
          ClerkResult.success(userWith("user_1", emptyList()))
        }
      val result = RestoreCredentials.createIfMissing()

      assertTrue(result is ClerkResult.Failure)
      coVerify(exactly = 1) { userApi.createPasskey(any(), any()) }
      val state = RestoreCredentialStore.read()
      assertEquals("user_1", state.deviceKeyUserId)
      assertEquals("passkey_1", state.deviceKeyPasskeyId)
    }

  @Test
  fun `a replacement keeps the cloud backup choice the restore credential was created with`() =
    runTest {
      signedInAs("user_1")
      stubSuccessfulCreate()
      val requests = mutableListOf<CreateRestoreCredentialRequest>()
      val request = slot<CreateRestoreCredentialRequest>()
      coEvery { credentialManager.createCredential(eq(context), capture(request)) } answers
        {
          requests += request.captured
          CreateRestoreCredentialResponse(REGISTRATION_RESPONSE_JSON)
        }
      RestoreCredentials.create(isCloudBackupEnabled = false)

      signedInAs("user_1", passkeys = emptyList())
      coEvery { userApi.getUser(any(), any()) } returns
        ClerkResult.success(userWith("user_1", emptyList()))
      RestoreCredentials.createIfMissing()

      assertEquals(2, requests.size)
      assertTrue(requests.none { it.isCloudBackupEnabled })
    }

  @Test
  fun `a device restored outside AuthView records its restore credential`() = runTest {
    val userFlow = MutableStateFlow<User?>(null)
    every { Clerk.userFlow } returns userFlow
    stubSuccessfulCreate()
    val watcher = startWatcher()
    signedOut()
    stubRestoreCredential()
    val restoreKey = restorePasskey("passkey_restore", lastUsedAt = 1_000)
    coEvery { signInApi.attemptFirstFactor("sign_in_1", any()) } answers
      {
        signedInAs("user_1", sessionId = "session_restored", passkeys = listOf(restoreKey))
        userFlow.value = userWith("user_1", listOf(restoreKey))
        ClerkResult.success(
          SignIn(
            id = "sign_in_1",
            status = SignIn.Status.COMPLETE,
            createdSessionId = "session_restored",
          )
        )
      }

    RestoreCredentials.signIn()
    runCurrent()
    watcher.cancel()

    val state = RestoreCredentialStore.read()
    assertEquals("user_1", state.deviceKeyUserId)
    assertEquals("passkey_restore", state.deviceKeyPasskeyId)
    coVerify(exactly = 0) { userApi.createPasskey(any(), any()) }
  }

  @Test
  fun `a restored device finds its restore credential after the user renamed it`() = runTest {
    signInWithRestoreCredential()
    stubSuccessfulCreate()

    signedInAs(
      "user_1",
      sessionId = "session_restored",
      passkeys = listOf(preparedPasskey("passkey_renamed", lastUsedAt = 1_000, name = "Old phone")),
    )
    RestoreCredentials.createIfMissing()

    val state = RestoreCredentialStore.read()
    assertEquals("passkey_renamed", state.deviceKeyPasskeyId)
    assertNull(state.restoredSessionId)
  }

  private fun TestScope.startWatcher() =
    backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
      RestoreCredentials.replaceDeviceKeyWhenItStops()
    }

  @Test
  fun `a replacement is skipped when this device cannot save its restore state`() = runTest {
    signedInAs("user_1")
    stubSuccessfulCreate()
    RestoreCredentials.createIfMissing()

    signedInAs("user_1", passkeys = emptyList())
    coEvery { userApi.getUser(any(), any()) } returns
      ClerkResult.success(userWith("user_1", emptyList()))
    val result = restoringWritableState {
      blockRestoreStateWrites()
      RestoreCredentials.createIfMissing()
    }

    assertTrue(result is ClerkResult.Failure)
    coVerify(exactly = 1) { userApi.createPasskey(any(), any()) }
    coVerify(exactly = 1) { credentialManager.createCredential(any(), any()) }
    assertEquals("passkey_1", RestoreCredentialStore.read().deviceKeyPasskeyId)
  }

  @Test
  fun `a replacement this device cannot record is removed from the account`() = runTest {
    signedInAs("user_1")
    stubSuccessfulCreate()
    RestoreCredentials.createIfMissing()

    signedInAs("user_1", passkeys = emptyList())
    coEvery { userApi.getUser(any(), any()) } returns
      ClerkResult.success(userWith("user_1", emptyList()))
    coEvery { userApi.attemptPasskeyVerification(any(), any(), any(), any()) } answers
      {
        blockRestoreStateWrites()
        ClerkResult.success(preparedPasskey("passkey_2"))
      }
    val result = restoringWritableState { RestoreCredentials.createIfMissing() }

    assertTrue(result is ClerkResult.Failure)
    coVerify(exactly = 1) { userApi.deletePasskey("passkey_2", any()) }
    coVerify(exactly = 0) { userApi.updatePasskey("passkey_2", any(), any()) }
    val state = RestoreCredentialStore.read()
    assertEquals("passkey_1", state.deviceKeyPasskeyId)
    assertEquals(RestorePasskey(userId = "user_1", passkeyId = "passkey_1"), state.createdPasskey)
  }

  private fun blockRestoreStateWrites() {
    restoreStateTempFile().mkdirs()
  }

  private inline fun <T> restoringWritableState(block: () -> T): T =
    try {
      block()
    } finally {
      restoreStateTempFile().deleteRecursively()
    }

  private fun restoreStateTempFile() =
    File(checkNotNull(RestoreCredentialStore.directory()), "clerk_restore_credential.json.tmp")

  private fun signedInAs(
    userId: String,
    sessionId: String = session.id,
    passkeys: List<Passkey> = listOf(preparedPasskey("passkey_1"), preparedPasskey("passkey_2")),
  ) {
    val signedInSession = session.copy(id = sessionId)
    every { Clerk.activeSession } returns signedInSession
    every { Clerk.session } returns signedInSession
    every { Clerk.user } returns userWith(userId, passkeys)
  }

  private fun userWith(userId: String, passkeys: List<Passkey>): User =
    mockk(relaxed = true) {
      every { id } returns userId
      every { this@mockk.passkeys } returns passkeys
    }

  private suspend fun signInWithRestoreCredential() {
    signedOut()
    stubRestoreCredential()
    coEvery { signInApi.attemptFirstFactor("sign_in_1", any()) } returns
      ClerkResult.success(
        SignIn(
          id = "sign_in_1",
          status = SignIn.Status.COMPLETE,
          createdSessionId = "session_restored",
        )
      )
    RestoreCredentials.signInOnFirstLaunch()
  }

  private fun restorePasskey(id: String, lastUsedAt: Long?): Passkey =
    preparedPasskey(id, lastUsedAt = lastUsedAt, name = RestoreCredentials.PASSKEY_NAME)

  private fun signedOut() {
    every { Clerk.activeSession } returns null
    every { Clerk.session } returns null
    every { Clerk.user } returns null
  }

  private fun stubRestoreCredential() {
    val restoreCredential = mockk<RestoreCredential>()
    every { restoreCredential.authenticationResponseJson } returns AUTHENTICATION_RESPONSE_JSON
    coEvery { signInApi.createSignIn(any()) } returns ClerkResult.success(pendingSignIn())
    coEvery { credentialManager.getCredential(eq(context), any()) } returns
      GetCredentialResponse(restoreCredential)
  }

  private fun stubSuccessfulCreate() {
    coEvery { userApi.createPasskey(any(), any()) } returnsMany
      listOf(
        ClerkResult.success(preparedPasskey("passkey_1")),
        ClerkResult.success(preparedPasskey("passkey_2")),
      )
    coEvery { credentialManager.createCredential(eq(context), any()) } returns
      CreateRestoreCredentialResponse(REGISTRATION_RESPONSE_JSON)
    coEvery { userApi.attemptPasskeyVerification(any(), any(), any(), any()) } returns
      ClerkResult.success(preparedPasskey())
  }

  private fun preparedPasskey(
    id: String = "passkey_1",
    lastUsedAt: Long? = null,
    name: String = "Restore credential",
  ): Passkey {
    return Passkey(
      id = id,
      name = name,
      verification = Verification(nonce = REGISTRATION_REQUEST_JSON),
      createdAt = 0,
      updatedAt = 0,
      lastUsedAt = lastUsedAt,
    )
  }

  private fun pendingSignIn(): SignIn {
    return SignIn(
      id = "sign_in_1",
      status = SignIn.Status.NEEDS_FIRST_FACTOR,
      firstFactorVerification = Verification(nonce = AUTHENTICATION_REQUEST_JSON),
    )
  }

  private companion object {
    const val REGISTRATION_REQUEST_JSON = """{"challenge":"challenge","user":{"id":"dXNlcl8x"}}"""
    const val REGISTRATION_RESPONSE_JSON =
      """{"id":"credential_1","type":"public-key","response":{}}"""
    const val AUTHENTICATION_REQUEST_JSON = """{"challenge":"challenge"}"""
    const val AUTHENTICATION_RESPONSE_JSON =
      """{"id":"credential_1","type":"public-key","response":{}}"""
  }
}
