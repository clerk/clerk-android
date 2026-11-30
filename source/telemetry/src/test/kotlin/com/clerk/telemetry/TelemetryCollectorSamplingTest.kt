package com.clerk.telemetry

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

@OptIn(ExperimentalCoroutinesApi::class)
class TelemetryCollectorSamplingTest {

  @Test
  fun globalSamplingSkipsASeedAboveTheRate() = runTest {
    val posted = mutableListOf<String>()
    val collector =
      collector(posted, TelemetryCollectorOptions(samplingRate = 0.5), random = { 0.9 })

    collector.record(event("skipped"))
    collector.flush()

    assertEquals(emptyList(), sentEvents(posted))
  }

  @Test
  fun globalSamplingRecordsASeedWithinTheRate() = runTest {
    val posted = mutableListOf<String>()
    val collector =
      collector(posted, TelemetryCollectorOptions(samplingRate = 0.5), random = { 0.1 })

    collector.record(event("recorded"))
    collector.flush()

    assertEquals(listOf("recorded"), sentEvents(posted))
  }

  @Test
  fun eventSamplingSkipsASeedAboveTheEventRate() = runTest {
    val posted = mutableListOf<String>()
    val collector = collector(posted, TelemetryCollectorOptions(), random = { 0.6 })

    collector.record(event("skipped", eventSamplingRate = 0.5))
    collector.record(event("recorded", eventSamplingRate = 0.7))
    collector.flush()

    assertEquals(listOf("recorded"), sentEvents(posted))
  }

  @Test
  fun throttledEventsAreSkipped() = runTest {
    val posted = mutableListOf<String>()
    val throttled = mutableSetOf("skipped")
    val collector =
      collector(
        posted,
        TelemetryCollectorOptions(),
        throttler = FakeThrottler { event -> event.event in throttled },
      )

    collector.record(event("skipped"))
    collector.record(event("recorded"))
    collector.flush()

    assertEquals(listOf("recorded"), sentEvents(posted))
  }

  @Test
  fun disablingThrottlingBypassesSamplingAndTheThrottler() = runTest {
    val posted = mutableListOf<String>()
    val collector =
      collector(
        posted,
        TelemetryCollectorOptions(samplingRate = 0.0, disableThrottling = true),
        random = { 1.0 },
        throttler = FakeThrottler { true },
      )

    collector.record(event("recorded"))
    collector.flush()

    assertEquals(listOf("recorded"), sentEvents(posted))
  }

  @Test
  fun flushesOnItsOwnWhenTheBufferReachesMaxBufferSize() = runTest {
    val posted = mutableListOf<String>()
    val collector = collector(posted, TelemetryCollectorOptions(maxBufferSize = 2))

    collector.record(event("first"))
    runCurrent()
    assertEquals(emptyList(), sentEvents(posted))

    collector.record(event("second"))
    runCurrent()

    assertEquals(listOf("first", "second"), sentEvents(posted))
  }

  @Test
  fun flushesBufferedEventsAfterTheInterval() = runTest {
    val posted = mutableListOf<String>()
    val collector = collector(posted, TelemetryCollectorOptions(flushIntervalSeconds = 30))

    collector.record(event("buffered"))
    advanceTimeBy(29_999)
    runCurrent()
    assertEquals(emptyList(), sentEvents(posted))

    advanceTimeBy(1)
    runCurrent()

    assertEquals(listOf("buffered"), sentEvents(posted))
  }

  @Test
  fun theIntervalFlushSkipsAnEmptyBuffer() = runTest {
    val posted = mutableListOf<String>()
    collector(posted, TelemetryCollectorOptions(flushIntervalSeconds = 1))

    advanceTimeBy(10_000)
    runCurrent()

    assertEquals(emptyList(), posted)
  }

  private fun TestScope.collector(
    posted: MutableList<String>,
    options: TelemetryCollectorOptions,
    random: () -> Double = { 0.0 },
    throttler: TelemetryEventThrottler = FakeThrottler { false },
  ) =
    TelemetryCollector(
      options = options,
      transport = { _, body -> posted += body },
      environment =
        ClerkTelemetryEnvironment(
          sdkVersion = "0.0.0",
          instanceTypeProvider = { "development" },
          telemetryEnabledProvider = { true },
          debugModeEnabledProvider = { false },
          publishableKeyProvider = { null },
        ),
      throttler = throttler,
      json = Json { encodeDefaults = true },
      endpointBaseUrl = "https://telemetry.test",
      random = random,
      scope = backgroundScope,
    )

  private class FakeThrottler(private val isThrottled: (TelemetryEvent) -> Boolean) :
    TelemetryEventThrottler {
    override suspend fun isEventThrottled(event: TelemetryEvent) = isThrottled(event)
  }

  private fun event(name: String, eventSamplingRate: Double? = null) =
    TelemetryEventRaw(event = name, payload = emptyMap(), eventSamplingRate = eventSamplingRate)

  private fun sentEvents(bodies: List<String>): List<String> = bodies.flatMap { body ->
    Json.parseToJsonElement(body).jsonObject.getValue("events").jsonArray.map {
      it.jsonObject.getValue("event").jsonPrimitive.content
    }
  }
}
