package com.exify.sync.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClockSyncEngineTest {
  @Test
  fun onPong_recoversTrueClockOffset_despiteAsymmetricRttSpikes() {
    val engine = ClockSyncEngine()
    val trueOffsetUs = 250_000L
    val scenarios =
      listOf(
        Pair(2_000L, 2_000L),
        Pair(2_100L, 42_000L),
        Pair(1_900L, 1_900L),
        Pair(2_000L, 1_800L),
        Pair(55_000L, 2_000L),
        Pair(1_800L, 1_900L),
      )

    var t1 = 1_000_000L
    for ((upDelayUs, downDelayUs) in scenarios) {
      val t2 = t1 + trueOffsetUs + upDelayUs
      val t3 = t2 + 100L
      val t4 = t3 - trueOffsetUs + downDelayUs
      engine.onPong(t1ClientUs = t1, t2ServerUs = t2, t3ServerUs = t3, t4ClientUs = t4)
      t1 += 50_000L
    }

    val snapshot = engine.snapshot()
    assertTrue(snapshot.isSynced)
    assertEquals(250.0, snapshot.offsetMs, 2.0)
    assertTrue(snapshot.minRttMs < 4.5)
  }

  @Test
  fun toServerTimeUs_appliesEstimatedOffset() {
    val engine = ClockSyncEngine()
    val offsetUs = -120_000L
    repeat(4) { i ->
      val t1 = 10_000_000L + i * 50_000L
      val t2 = t1 + offsetUs + 1_500L
      val t3 = t2 + 50L
      val t4 = t3 - offsetUs + 1_500L
      engine.onPong(t1, t2, t3, t4)
    }
    assertEquals(19_880_000L, engine.toServerTimeUs(20_000_000L))
  }
}
