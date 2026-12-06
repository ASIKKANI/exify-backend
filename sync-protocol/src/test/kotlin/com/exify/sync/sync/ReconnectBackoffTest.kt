package com.exify.sync.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconnectBackoffTest {

  @Test
  fun nextDelayMs_growsExponentiallyAndCapsAtMax() {
    val backoff = ReconnectBackoff(baseDelayMs = 500L, maxDelayMs = 8_000L)
    assertEquals(500L, backoff.nextDelayMs(0.0))
    assertEquals(1_000L, backoff.nextDelayMs(0.0))
    assertEquals(2_000L, backoff.nextDelayMs(0.0))
    assertEquals(4_000L, backoff.nextDelayMs(0.0))
    assertEquals(8_000L, backoff.nextDelayMs(0.0))
    assertEquals(8_000L, backoff.nextDelayMs(0.0))

    backoff.reset()
    assertEquals(0, backoff.currentAttempt())
    val jittered = backoff.nextDelayMs(0.2)
    assertTrue(jittered in 590L..610L)
  }
}
