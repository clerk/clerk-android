package com.clerk.api.biometriccredential

import android.util.Base64
import com.clerk.api.Clerk
import com.clerk.api.locale.LocaleProvider
import com.clerk.api.network.ClerkApi
import com.clerk.api.network.api.BiometricCredentialApi
import com.clerk.api.network.api.SignInApi
import com.clerk.api.network.model.environment.AuthConfig
import com.clerk.api.network.model.environment.Environment
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.error.Error
import com.clerk.api.network.model.verification.Verification
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.session.Session
import com.clerk.api.signin.SignIn
import com.clerk.api.storage.StorageCipher
import com.clerk.api.storage.StorageHelper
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
import java.security.KeyStoreException
import java.util.Locale
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class BiometricCredentialsTest {

  @get:Rule val temporaryFolder = TemporaryFolder()

  private lateinit var previousCredentialStore: BiometricCredentialLocalStore
  private lateinit var previousKeyManager: BiometricCredentialKeyManager
  private lateinit var credentialStore: InMemoryCredentialStore
  private lateinit var keyManager: FakeKeyManager
  private lateinit var previousLocale: Locale
  private lateinit var previousStorageDispatcher: CoroutineDispatcher

  @Before
  fun setUp() {
    previousCredentialStore = BiometricCredentials.credentialStore
    previousKeyManager = BiometricCredentials.keyManager
    previousStorageDispatcher = BiometricCredentials.storageDispatcher
    previousLocale = Locale.getDefault()
    credentialStore = InMemoryCredentialStore()
    keyManager = FakeKeyManager()
    BiometricCredentials.credentialStore = credentialStore
    BiometricCredentials.keyManager = keyManager
    Clerk.applicationId = APP_IDENTIFIER
    StorageHelper.storageCipherFactoryOverride = { PassthroughStorageCipher() }
    StorageHelper.reset(RuntimeEnvironment.getApplication())
    BiometricCredentialStorage.fileStore =
      BiometricCredentialFileStore(File(temporaryFolder.root, "clerk"))
  }

  @After
  fun tearDown() {
    BiometricCredentials.credentialStore = previousCredentialStore
    BiometricCredentials.keyManager = previousKeyManager
    BiometricCredentials.storageDispatcher = previousStorageDispatcher
    Clerk.applicationId = null
    Clerk.environment = null
    Clerk.updateClient(com.clerk.api.network.model.client.Client())
    Locale.setDefault(previousLocale)
    LocaleProvider.cleanup()
    StorageHelper.resetToUninitializedForTesting()
    StorageHelper.storageCipherFactoryOverride = null
    BiometricCredentialStorage.fileStore = null
    unmockkAll()
  }

  @Test
  fun `enrollment cleanup preserves credentials belonging to another user`() {
    credentialStore.credentials += credential(id = "td_keep", userId = "user_1")
    credentialStore.credentials += credential(id = "td_old", userId = "user_1")
    credentialStore.credentials += credential(id = "td_other", userId = "user_2")

    BiometricCredentials.removeOtherLocalCredentialsForCurrentApp(
      userId = "user_1",
      keeping = biometricCredential(id = "td_keep"),
    )

    assertEquals(setOf("td_keep", "td_other"), credentialStore.credentials.map { it.id }.toSet())
    assertEquals(listOf("tdlk_td_old"), keyManager.deletedKeyIds)
  }

  @Test
  fun `enrollment defaults to a strict key and persists that policy`() = runTest {
    verifyEnrollmentPolicy(requestedPolicy = null)
  }

  @Test
  fun `explicit PIN capable enrollment remains available for sign in`() = runTest {
    verifyEnrollmentPolicy(BiometricCredentialPolicy.BIOMETRY_OR_DEVICE_PASSCODE)
  }

  @Test
  fun `enrollment fails and revokes the credential when the local save fails`() = runTest {
    credentialStore.saveFails = true
    val api = mockEnrollment()
    coEvery { api.revoke(any(), any()) } returns ClerkResult.success(biometricCredential("td_1"))

    val result = BiometricCredentials.enroll()

    assertTrue(result is ClerkResult.Failure)
    coVerify(exactly = 1) { api.revoke("td_1", any()) }
    assertEquals(listOf("key_1"), keyManager.deletedKeyIds)
    assertTrue(credentialStore.credentials.isEmpty())
  }

  @Test
  fun `enrollment cancelled while saving rolls back the credential, record and key`() = runTest {
    val api = mockEnrollment()
    var revokeCompleted = false
    coEvery { api.revoke(any(), any()) } coAnswers
      {
        suspendLikeANetworkCall()
        revokeCompleted = true
        ClerkResult.success(biometricCredential("td_1"))
      }

    val job = launchEnrollmentCancelledDuringSave()

    assertTrue(job.isCancelled)
    coVerify(exactly = 1) { api.revoke("td_1", any()) }
    assertTrue(revokeCompleted, "revoke must run to completion despite cancellation")
    assertEquals(listOf("td_1"), credentialStore.deletedIds)
    assertTrue(credentialStore.credentials.isEmpty())
    assertEquals(listOf("key_1"), keyManager.deletedKeyIds)
  }

  @Test
  fun `enrollment cancelled while saving still removes the record and key when revoke fails`() =
    runTest {
      val api = mockEnrollment()
      coEvery { api.revoke(any(), any()) } coAnswers
        {
          yield()
          throw IOException("revoke failed")
        }

      val job = launchEnrollmentCancelledDuringSave()

      assertTrue(job.isCancelled)
      coVerify(exactly = 1) { api.revoke("td_1", any()) }
      assertEquals(listOf("td_1"), credentialStore.deletedIds)
      assertTrue(credentialStore.credentials.isEmpty())
      assertEquals(listOf("key_1"), keyManager.deletedKeyIds)
    }

  @Test
  fun `enrollment returns a failure and deletes the new key when signing throws`() = runTest {
    mockEnrollment()
    keyManager.onSign = { throw KeyStoreException("corrupt key") }

    val result = BiometricCredentials.enroll()

    assertTrue(result is ClerkResult.Failure)
    assertEquals(listOf("key_1"), keyManager.deletedKeyIds)
  }

  @Test
  fun `enrollment cancelled during the biometric prompt deletes the new key`() = runTest {
    mockEnrollment()
    keyManager.onSign = { awaitCancellation() }

    val job = launch { BiometricCredentials.enroll() }
    runCurrent()
    job.cancelAndJoin()

    assertTrue(job.isCancelled)
    assertEquals(listOf("key_1"), keyManager.deletedKeyIds)
  }

  @Test
  fun `default enrollment availability requires strong biometrics`() {
    keyManager.supportedPolicies = setOf(BiometricCredentialPolicy.BIOMETRY_OR_DEVICE_PASSCODE)
    assertFalse(BiometricCredentials.deviceSupportsBiometricAuthentication)

    keyManager.supportedPolicies = setOf(BiometricCredentialPolicy.BIOMETRY_CURRENT_SET)
    assertTrue(BiometricCredentials.deviceSupportsBiometricAuthentication)
  }

  @Test
  fun `client failures use the biometric credential error code`() = runTest {
    Clerk.updateClient(com.clerk.api.network.model.client.Client())

    val result = BiometricCredentials.enroll()

    assertTrue(result is ClerkResult.Failure)
    assertEquals("biometric_credential_client_error", result.error?.errors?.single()?.code)
  }

  @Test
  fun `failed account cleanup remains queued until retry succeeds`() {
    credentialStore.credentials += credential(id = "td_1", userId = "user_1")
    credentialStore.deleteFails = true

    assertFailsWith<IllegalStateException> {
      BiometricCredentials.forgetLocalCredentialsAfterAccountDeletion("user_1")
    }
    assertEquals(setOf("user_1"), BiometricCredentialPendingCleanupStore.all())

    credentialStore.deleteFails = false
    BiometricCredentials.retryPendingLocalCredentialCleanup()

    assertTrue(BiometricCredentialPendingCleanupStore.all().isEmpty())
    assertTrue(credentialStore.credentials.isEmpty())
  }

  @Test
  fun `failed key deletion retains credential and queued cleanup until retry succeeds`() {
    credentialStore.credentials += credential(id = "td_1", userId = "user_1")
    keyManager.deleteFailuresRemaining = 1

    assertFailsWith<IllegalStateException> {
      BiometricCredentials.forgetLocalCredentialsAfterAccountDeletion("user_1")
    }
    assertEquals(setOf("user_1"), BiometricCredentialPendingCleanupStore.all())
    assertEquals(listOf("td_1"), credentialStore.credentials.map { it.id })

    BiometricCredentials.retryPendingLocalCredentialCleanup()

    assertTrue(BiometricCredentialPendingCleanupStore.all().isEmpty())
    assertTrue(credentialStore.credentials.isEmpty())
    assertEquals(listOf("tdlk_td_1", "tdlk_td_1"), keyManager.deleteAttempts)
  }

  @Test
  fun `revoking the current credential works when biometrics are unavailable`() = runTest {
    credentialStore.credentials += credential(id = "td_1", userId = "user_1")
    keyManager.supportedPolicies = emptySet()
    val api = mockRevoke(ClerkResult.success(biometricCredential("td_1")))

    val result = BiometricCredentials.revokeCurrentBiometricCredential()

    assertTrue(result is ClerkResult.Success)
    coVerify(exactly = 1) { api.revoke("td_1", any()) }
    assertTrue(credentialStore.credentials.isEmpty())
  }

  @Test
  fun `revoking the current credential works when the local key is missing`() = runTest {
    credentialStore.credentials += credential(id = "td_1", userId = "user_1")
    keyManager.hasKeys = false
    val api = mockRevoke(ClerkResult.success(biometricCredential("td_1")))

    val result = BiometricCredentials.revokeCurrentBiometricCredential()

    assertTrue(result is ClerkResult.Success)
    coVerify(exactly = 1) { api.revoke("td_1", any()) }
    assertTrue(credentialStore.credentials.isEmpty())
  }

  @Test
  fun `revoking the current credential forgets a credential already revoked on the server`() =
    runTest {
      credentialStore.credentials += credential(id = "td_1", userId = "user_1")
      mockRevoke(
        ClerkResult.apiFailure(
          ClerkErrorResponse(
            errors = listOf(Error(message = "not found", code = "resource_not_found"))
          )
        )
      )

      val result = BiometricCredentials.revokeCurrentBiometricCredential()

      assertTrue(result is ClerkResult.Success)
      assertTrue(credentialStore.credentials.isEmpty())
    }

  @Test
  fun `biometric credential sign in includes the configured locale`() = runTest {
    credentialStore.credentials += credential(id = "td_1", userId = "user_1")
    Clerk.environment =
      mockk<Environment> {
        every { authConfig } returns
          AuthConfig(
            singleSessionMode = false,
            nativeSettings =
              AuthConfig.NativeSettings(apiEnabled = true, biometricSignInEnabled = true),
          )
      }
    Locale.setDefault(Locale.CANADA_FRENCH)
    LocaleProvider.initialize()
    val signInApi = mockk<SignInApi>()
    val createParams = slot<Map<String, String>>()
    mockkObject(ClerkApi)
    every { ClerkApi.signIn } returns signInApi
    coEvery { signInApi.createSignIn(capture(createParams)) } returns
      ClerkResult.success(
        SignIn(
          id = "si_1",
          firstFactorVerification =
            Verification(
              biometricCredentialChallenge =
                BiometricCredentialChallenge(
                  challenge = "challenge",
                  challengeId = "challenge_1",
                  biometricCredentialId = "td_1",
                  clientData = "client-data",
                  expiresAt = 1_000,
                )
            ),
        )
      )
    coEvery { signInApi.attemptFirstFactor(any(), any()) } returns
      ClerkResult.success(SignIn(id = "si_1", status = SignIn.Status.COMPLETE))

    val result = BiometricCredentials.signIn()

    assertTrue(result is ClerkResult.Success)
    assertEquals("fr-CA", createParams.captured["locale"])
    assertEquals(
      listOf(BiometricCredentialPolicy.BIOMETRY_OR_DEVICE_PASSCODE),
      keyManager.signingPolicies,
    )
  }

  private suspend fun verifyEnrollmentPolicy(requestedPolicy: BiometricCredentialPolicy?) {
    mockEnrollment()

    val result =
      if (requestedPolicy == null) BiometricCredentials.enroll()
      else BiometricCredentials.enroll(policy = requestedPolicy)

    val expectedPolicy = requestedPolicy ?: BiometricCredentialPolicy.BIOMETRY_CURRENT_SET
    assertTrue(result is ClerkResult.Success)
    assertEquals(listOf(expectedPolicy), keyManager.creationPolicies)
    assertEquals(listOf(expectedPolicy), keyManager.signingPolicies)
    assertEquals(expectedPolicy, credentialStore.credentials.single().policy)
  }

  private suspend fun suspendLikeANetworkCall() = yield()

  private suspend fun TestScope.launchEnrollmentCancelledDuringSave(): Job {
    BiometricCredentials.storageDispatcher = StandardTestDispatcher(testScheduler)
    lateinit var job: Job
    credentialStore.onSave = { job.cancel() }
    job = launch { BiometricCredentials.enroll() }
    job.join()
    return job
  }

  private fun mockEnrollment(): BiometricCredentialApi {
    val api = mockk<BiometricCredentialApi>()
    val session =
      mockk<Session> {
        every { id } returns "sess_1"
        every { status } returns Session.SessionStatus.ACTIVE
      }
    mockkObject(Clerk, ClerkApi)
    every { Clerk.session } returns session
    every { Clerk.user } returns mockk<User> { every { id } returns "user_1" }
    every { Clerk.applicationId } returns APP_IDENTIFIER
    every { Clerk.environment } returns
      mockk<Environment> {
        every { authConfig } returns
          AuthConfig(
            singleSessionMode = false,
            nativeSettings =
              AuthConfig.NativeSettings(apiEnabled = true, biometricSignInEnabled = true),
          )
      }
    every { ClerkApi.biometricCredential } returns api
    coEvery { api.prepareEnrollment(any(), any(), any(), any(), any(), any()) } returns
      ClerkResult.success(
        BiometricCredentialChallenge(
          challenge = "challenge",
          challengeId = "challenge_1",
          clientData = "client-data",
          expiresAt = 1_000,
        )
      )
    coEvery {
      api.attemptEnrollment(any(), any(), any(), any(), any(), any(), any(), any())
    } returns ClerkResult.success(biometricCredential("td_1"))
    return api
  }

  private fun mockRevoke(
    result: ClerkResult<BiometricCredential, ClerkErrorResponse>
  ): BiometricCredentialApi {
    val api = mockEnrollment()
    coEvery { api.list(any()) } returns
      ClerkResult.success(
        listOf(biometricCredential("td_1").copy(status = BiometricCredential.Status.ACTIVE))
      )
    coEvery { api.revoke(any(), any()) } returns result
    return api
  }

  private fun credential(id: String, userId: String) =
    BiometricCredentialLocalRecord(
      id = id,
      localKeyId = "tdlk_$id",
      userId = userId,
      appIdentifier = APP_IDENTIFIER,
      createdAt = 1,
      updatedAt = 1,
    )

  private fun biometricCredential(id: String) =
    BiometricCredential(id = id, appIdentifier = APP_IDENTIFIER, createdAt = 1, updatedAt = 1)

  private class InMemoryCredentialStore : BiometricCredentialLocalStore {
    val credentials = mutableListOf<BiometricCredentialLocalRecord>()
    var deleteFails = false
    var saveFails = false
    val deletedIds = mutableListOf<String>()
    var onSave: (() -> Unit)? = null

    override fun all(): List<BiometricCredentialLocalRecord> = credentials.toList()

    override fun save(credential: BiometricCredentialLocalRecord) {
      if (saveFails) throw IOException("save failed")
      credentials.removeAll { it.id == credential.id }
      credentials += credential
      onSave?.invoke()
    }

    override fun delete(id: String) {
      check(!deleteFails) { "delete failed" }
      credentials.removeAll { it.id == id }
      deletedIds += id
    }
  }

  private class FakeKeyManager : BiometricCredentialKeyManager {
    val deletedKeyIds = mutableListOf<String>()
    val deleteAttempts = mutableListOf<String>()
    val creationPolicies = mutableListOf<BiometricCredentialPolicy>()
    val signingPolicies = mutableListOf<BiometricCredentialPolicy>()
    var supportedPolicies = BiometricCredentialPolicy.entries.toSet()
    var deleteFailuresRemaining = 0
    var hasKeys = true
    var onSign: suspend () -> Unit = {}

    override fun isSupported(policy: BiometricCredentialPolicy): Boolean =
      policy in supportedPolicies

    override fun createKey(policy: BiometricCredentialPolicy): BiometricCredentialLocalKey {
      creationPolicies += policy
      return BiometricCredentialLocalKey("key_1", "public-key", policy = policy)
    }

    override suspend fun sign(
      clientData: String,
      localKeyId: String,
      policy: BiometricCredentialPolicy,
      promptTitle: String,
      promptSubtitle: String?,
    ): BiometricCredentialKeySignature {
      signingPolicies += policy
      onSign()
      return BiometricCredentialKeySignature(clientData = clientData, signature = "signature")
    }

    override fun hasKey(localKeyId: String): Boolean = hasKeys

    override fun deleteKey(localKeyId: String) {
      deleteAttempts += localKeyId
      if (deleteFailuresRemaining > 0) {
        deleteFailuresRemaining -= 1
        error("key deletion failed")
      }
      deletedKeyIds += localKeyId
    }
  }

  private class PassthroughStorageCipher : StorageCipher {
    override fun encrypt(plaintext: String): String =
      Base64.encodeToString(plaintext.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)

    override fun decrypt(ciphertext: String): String =
      String(Base64.decode(ciphertext, Base64.NO_WRAP), Charsets.UTF_8)
  }

  private companion object {
    const val APP_IDENTIFIER = "com.example.app"
  }
}
