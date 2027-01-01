package com.clerk.api.configuration

import android.content.Context
import com.clerk.api.Clerk
import com.clerk.api.ClerkConfigurationOptions
import com.clerk.api.FrameworkIntegrationApi
import com.clerk.api.SharedSessionSyncConfig
import com.clerk.api.appversion.appVersionTestEnvironment
import com.clerk.api.configuration.connectivity.NetworkConnectivityMonitor
import com.clerk.api.configuration.lifecycle.AppLifecycleListener
import com.clerk.api.devicekey.DeviceKeyFactory
import com.clerk.api.devicekey.JvmDeviceKey
import com.clerk.api.network.ClerkApi
import com.clerk.api.network.model.client.Client
import com.clerk.api.network.model.environment.Environment
import com.clerk.api.network.model.environment.NativeDeviceBinding
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.storage.StorageHelper
import com.clerk.api.storage.StorageKey
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockkObject
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.verify
import java.io.IOException
import java.util.Base64
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class ConfigurationManagerDeviceBindingTest {
  private val context: Context = RuntimeEnvironment.getApplication()
  private val manager = ConfigurationManager()
  private val tokensSentByRequests = Collections.synchronizedList(mutableListOf<String?>())

  @Before
  fun setUp() {
    StorageHelper.initialize(context)
    StorageHelper.reset(context)
    Clerk.reset()
    mockkObject(Client.Companion, Environment.Companion, NetworkConnectivityMonitor)
    mockkObject(AppLifecycleListener)
    every { Client.serializer() } answers { callOriginal() }
    every { Environment.serializer() } answers { callOriginal() }
    every { NetworkConnectivityMonitor.configure(any(), any()) } returns Unit
    every { AppLifecycleListener.configure(any()) } returns Unit
    coEvery { Client.get() } coAnswers { offlineAfterRecordingToken() }
    coEvery { Client.getSkippingClientId() } coAnswers { offlineAfterRecordingToken() }
    coEvery { Environment.get() } coAnswers { offlineAfterRecordingToken() }
  }

  @After
  fun tearDown() {
    manager.reset()
    Clerk.reset()
    unmockkAll()
    StorageHelper.reset(context)
    NetworkConnectivityMonitor.resetForTesting()
  }

  @Test
  fun `shared session sync drops a device-bound token before the first request`() {
    StorageHelper.saveValue(StorageKey.DEVICE_TOKEN, BOUND_DEVICE_TOKEN)

    configure(sharedSessionSync = SharedSessionSyncConfig.enabled)
    awaitFirstRequests()

    assertNull(StorageHelper.loadValue(StorageKey.DEVICE_TOKEN))
    assertTrue(tokensSentByRequests.all { it == null }, "requests sent $tokensSentByRequests")
  }

  @Test
  fun `shared session sync keeps an unbound token`() {
    StorageHelper.saveValue(StorageKey.DEVICE_TOKEN, UNBOUND_DEVICE_TOKEN)

    configure(sharedSessionSync = SharedSessionSyncConfig.enabled)
    awaitFirstRequests()

    assertEquals(UNBOUND_DEVICE_TOKEN, StorageHelper.loadValue(StorageKey.DEVICE_TOKEN))
  }

  @Test
  fun `a signing runtime keeps its device-bound token`() {
    StorageHelper.saveValue(StorageKey.DEVICE_TOKEN, BOUND_DEVICE_TOKEN)

    configure(sharedSessionSync = null)
    awaitFirstRequests()

    assertEquals(BOUND_DEVICE_TOKEN, StorageHelper.loadValue(StorageKey.DEVICE_TOKEN))
  }

  @Test
  fun `launch creates no device key and signs nothing until the instance turns binding on`() =
    runBlocking {
      mockkObject(ClerkApi, DeviceKeyFactory)
      val binding = slot<DeviceBindingState>()
      every { ClerkApi.configure(any(), any(), any(), capture(binding), any()) } answers
        {
          callOriginal()
        }

      configure(sharedSessionSync = null)
      awaitFirstRequests()

      verify(exactly = 0) { DeviceKeyFactory.create(any()) }
      assertEquals(
        DeviceBinding.NotSigning(DeviceBinding.Reason.INSTANCE_OFF),
        binding.captured.current(DEVICE_KEY_WAIT, tokenHasCnf = false),
      )

      Clerk.environment =
        appVersionTestEnvironment().copy(nativeDeviceBinding = NativeDeviceBinding.OBSERVE)

      assertIs<DeviceBinding.Signing>(
        binding.captured.current(DEVICE_KEY_WAIT, tokenHasCnf = false)
      )
      verify(exactly = 1) { DeviceKeyFactory.create(any()) }
    }

  @OptIn(FrameworkIntegrationApi::class)
  @Test
  fun `only a host that opted in gets proofs from deviceBindingProof`() = runBlocking {
    for ((options, getsProof) in
      listOf(
        ClerkConfigurationOptions(proxyUrl = PROXY_URL) to false,
        ClerkConfigurationOptions(proxyUrl = PROXY_URL)
          .withCustomHeaders(mapOf("x-clerk-host-sdk" to "expo")) to false,
        ClerkConfigurationOptions(proxyUrl = PROXY_URL)
          .withCustomHeaders(mapOf("x-clerk-host-sdk" to "expo"))
          .withHostSignsRequests() to true,
      )) {
      val manager = ConfigurationManager()
      manager.configure(context, "pk_test_device_binding", options)
      Clerk.environment =
        appVersionTestEnvironment().copy(nativeDeviceBinding = NativeDeviceBinding.ENFORCE)

      val proof = manager.deviceBindingProof("GET", "$PROXY_URL/v1/client", null)

      assertEquals(getsProof, proof != null, "options $options")
      manager.reset()
      Clerk.reset()
    }
  }

  @OptIn(FrameworkIntegrationApi::class)
  @Test
  fun `a reset before a host's proof starts fails its request with an IOException`() =
    runBlocking<Unit> {
      val executor = Executors.newSingleThreadExecutor()
      val scope = CoroutineScope(SupervisorJob() + executor.asCoroutineDispatcher())
      val manager = ConfigurationManager(scope)
      val releaseScope = CountDownLatch(1)
      try {
        manager.configure(
          context,
          "pk_test_device_binding",
          ClerkConfigurationOptions(proxyUrl = PROXY_URL)
            .withCustomHeaders(mapOf("x-clerk-host-sdk" to "expo"))
            .withHostSignsRequests(),
        )
        Clerk.environment =
          appVersionTestEnvironment().copy(nativeDeviceBinding = NativeDeviceBinding.ENFORCE)
        executor.execute { releaseScope.await() }
        val scopeJob = scope.coroutineContext.job
        val childrenBefore = scopeJob.children.count()

        val proof =
          async(Dispatchers.IO) {
            runCatching { manager.deviceBindingProof("GET", "$PROXY_URL/v1/client", null) }
          }
        withTimeout(5.seconds) {
          while (scopeJob.children.count() == childrenBefore) delay(10.milliseconds)
        }
        manager.reset()
        releaseScope.countDown()

        assertIs<IOException>(withTimeout(5.seconds) { proof.await() }.exceptionOrNull())
      } finally {
        releaseScope.countDown()
        executor.shutdownNow()
      }
    }

  @Test
  fun `deleteDeviceKey deletes the stored device key`() = runBlocking {
    configure(sharedSessionSync = null)
    val before = JvmDeviceKey.getOrCreate().thumbprint

    assertTrue(manager.deleteDeviceKey())

    assertNotEquals(before, JvmDeviceKey.getOrCreate().thumbprint)
  }

  @Test
  fun `deleteDeviceKey does nothing before configure`() = runBlocking {
    val before = JvmDeviceKey.getOrCreate().thumbprint

    assertFalse(manager.deleteDeviceKey())

    assertEquals(before, JvmDeviceKey.getOrCreate().thumbprint)
  }

  @OptIn(FrameworkIntegrationApi::class)
  @Test
  fun `Clerk deleteDeviceKey reports false before initialize`() = runBlocking {
    assertFalse(Clerk.deleteDeviceKey())
  }

  private fun configure(sharedSessionSync: SharedSessionSyncConfig?) {
    manager.configure(
      context = context,
      publishableKey = "pk_test_device_binding",
      options =
        ClerkConfigurationOptions(
          proxyUrl = "https://proxy.example.com",
          sharedSessionSync = sharedSessionSync,
        ),
    )
  }

  private fun awaitFirstRequests() {
    coVerify(timeout = 5_000) { Client.get() }
    coVerify(timeout = 5_000) { Environment.get() }
  }

  private fun <T : Any> offlineAfterRecordingToken(): ClerkResult<T, Nothing> {
    tokensSentByRequests += StorageHelper.loadValue(StorageKey.DEVICE_TOKEN)
    return ClerkResult.unknownFailure(IOException("offline"))
  }

  private companion object {
    const val PROXY_URL = "https://proxy.example.com"
    val BOUND_DEVICE_TOKEN = jwt("""{"id":"client_bound","cnf":{"jkt":"0ZcOCORZNYy"}}""")
    val UNBOUND_DEVICE_TOKEN = jwt("""{"id":"client_unbound"}""")

    fun jwt(payload: String): String =
      listOf("""{"alg":"RS256"}""", payload).joinToString(".", postfix = ".signature") {
        Base64.getUrlEncoder().withoutPadding().encodeToString(it.toByteArray())
      }
  }
}
