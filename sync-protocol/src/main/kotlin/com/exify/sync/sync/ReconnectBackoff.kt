package com.exify.sync.sync

import kotlin.math.min

/**
 * Computes jittered exponential backoff delays for resilient WebSocket reconnection across
 * Wi-Fi <-> 5G cellular handoffs.
 */
class ReconnectBackoff(
  private val baseDelayMs: Long = 600L,
  private val maxDelayMs: Long = 15_000L,
) {
  private var attempts = 0

  fun reset() {
    attempts = 0
  }

  fun currentAttempt(): Int = attempts

  fun nextDelayMs(jitterFraction: Double = 0.0): Long {
    val shift = min(attempts, 6)
    val raw = min(maxDelayMs, baseDelayMs shl shift)
    attempts++
    val boundedJitter = jitterFraction.coerceIn(-0.2, 0.2)
    return (raw * (1.0 + boundedJitter)).toLong().coerceAtLeast(250L)
  }
}
