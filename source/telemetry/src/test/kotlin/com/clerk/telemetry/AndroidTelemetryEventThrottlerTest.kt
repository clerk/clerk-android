package com.clerk.telemetry

import android.content.Context
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class AndroidTelemetryEventThrottlerTest {

  private val context: Context = RuntimeEnvironment.getApplication()

  @Test
  fun throttlesARepeatedEventWithinTheTtl() = runBlocking {
    val throttler = AndroidTelemetryEventThrottler(context)

    assertFalse(throttler.isEventThrottled(event("method_called")))
    assertTrue(throttler.isEventThrottled(event("method_called")))
  }

  @Test
  fun aDifferentPayloadIsADifferentEvent() = runBlocking {
    val throttler = AndroidTelemetryEventThrottler(context)

    assertFalse(throttler.isEventThrottled(event("method_called", "signIn")))
    assertFalse(throttler.isEventThrottled(event("method_called", "signUp")))
  }

  @Test
  fun persistsSeenEventsAcrossInstances() = runBlocking {
    assertFalse(AndroidTelemetryEventThrottler(context).isEventThrottled(event("persisted")))

    assertTrue(AndroidTelemetryEventThrottler(context).isEventThrottled(event("persisted")))
  }

  @Test
  fun forgetsAnEventOnceItsTtlHasPassed() = runBlocking {
    val ttlMillis = 1L
    val throttler = AndroidTelemetryEventThrottler(context, cacheTtlMillis = ttlMillis)

    assertFalse(throttler.isEventThrottled(event("expiring")))
    val recordedBy = System.currentTimeMillis()
    while (System.currentTimeMillis() - recordedBy <= ttlMillis) Thread.sleep(1L)
    assertFalse(throttler.isEventThrottled(event("expiring")))
  }

  private fun event(name: String, method: String? = null) =
    TelemetryEvent(
      event = name,
      instanceType = "development",
      sdkName = "clerk-android",
      sdkVersion = "0.0.0",
      publishableKey = null,
      payload = method?.let { mapOf("method" to JsonPrimitive(it)) }.orEmpty(),
    )
}
