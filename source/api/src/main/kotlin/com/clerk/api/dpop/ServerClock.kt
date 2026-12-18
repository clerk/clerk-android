package com.clerk.api.dpop

import android.os.SystemClock
import kotlin.time.AbstractLongTimeSource
import kotlin.time.Clock
import kotlin.time.DurationUnit
import kotlin.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource

internal class ServerClock(
  private val localClock: Clock,
  private val elapsed: TimeSource = ElapsedRealtime,
) : Clock {
  @Volatile private var lastServerTime: ServerTime? = null

  fun record(serverTime: Instant) {
    lastServerTime = ServerTime(serverTime, elapsed.markNow())
  }

  override fun now(): Instant =
    lastServerTime?.let { it.recorded + it.mark.elapsedNow() } ?: localClock.now()

  private class ServerTime(val recorded: Instant, val mark: TimeMark)
}

/**
 * [TimeSource.Monotonic] reads System.nanoTime, which Android stops while the device sleeps.
 * [SystemClock.elapsedRealtimeNanos] keeps counting through sleep.
 */
internal object ElapsedRealtime : AbstractLongTimeSource(DurationUnit.NANOSECONDS) {
  override fun read(): Long = SystemClock.elapsedRealtimeNanos()
}
