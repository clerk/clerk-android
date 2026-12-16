package com.clerk.api.dpop

import kotlin.test.assertEquals
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TestTimeSource
import org.junit.Test

class ServerClockTest {
  private val localClock =
    object : Clock {
      var now = Instant.parse("2026-11-04T12:00:00Z")

      override fun now(): Instant = now
    }
  private val elapsed = TestTimeSource()
  private val serverClock = ServerClock(localClock, elapsed)

  @Test
  fun `before any server time the server clock reads local time`() {
    localClock.now += 5.seconds

    assertEquals(localClock.now, serverClock.now())
  }

  @Test
  fun `a server time advances by the time elapsed since it was recorded`() {
    serverClock.record(Instant.parse("2026-11-04T12:10:00Z"))
    elapsed += 5.seconds

    assertEquals(Instant.parse("2026-11-04T12:10:05Z"), serverClock.now())
  }

  @Test
  fun `a second server time replaces the first`() {
    serverClock.record(Instant.parse("2026-11-04T12:10:00Z"))
    serverClock.record(Instant.parse("2026-11-04T11:40:00Z"))

    assertEquals(Instant.parse("2026-11-04T11:40:00Z"), serverClock.now())
  }

  @Test
  fun `a device clock correction after a server time leaves the server time unchanged`() {
    localClock.now = Instant.parse("2026-11-04T11:40:00Z")
    serverClock.record(Instant.parse("2026-11-04T12:00:00Z"))

    localClock.now = Instant.parse("2026-11-04T12:00:00Z")
    elapsed += 1.minutes

    assertEquals(Instant.parse("2026-11-04T12:01:00Z"), serverClock.now())
  }
}
