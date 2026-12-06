package com.exify.sync.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DriftCompensatorTest {
  @Test
  fun evaluate_holdsNormalSpeedWithinDeadband() {
    val compensator = DriftCompensator()
    val decision = compensator.evaluate(actualPositionMs = 10_010L, expectedPositionMs = 10_000.0, nowMonoMs = 1_000L)
    assertEquals(DriftAction.HoldNormalSpeed, decision.action)
  }

  @Test
  fun evaluate_slowsDownWhenAheadAndSpeedsUpWhenBehind() {
    val compensator = DriftCompensator()
    val ahead = compensator.evaluate(actualPositionMs = 10_040L, expectedPositionMs = 10_000.0, nowMonoMs = 1_000L)
    assertTrue(ahead.action is DriftAction.AdjustSpeed)
    val slowSpeed = (ahead.action as DriftAction.AdjustSpeed).speed
    assertTrue("Expected speed < 1.0f when ahead, got $slowSpeed", slowSpeed < 1.0f && slowSpeed >= 0.96f)

    compensator.reset()
    val behind = compensator.evaluate(actualPositionMs = 9_960L, expectedPositionMs = 10_000.0, nowMonoMs = 1_000L)
    assertTrue(behind.action is DriftAction.AdjustSpeed)
    val fastSpeed = (behind.action as DriftAction.AdjustSpeed).speed
    assertTrue("Expected speed > 1.0f when behind, got $fastSpeed", fastSpeed > 1.0f && fastSpeed <= 1.04f)
  }

  @Test
  fun evaluate_appliesHysteresisUntilSettledBelowExitThreshold() {
    val compensator = DriftCompensator(deadbandMs = 15.0, hysteresisExitMs = 6.0)
    assertTrue(compensator.evaluate(10_025L, 10_000.0, 1_000L).action is DriftAction.AdjustSpeed)
    assertTrue(compensator.evaluate(10_010L, 10_000.0, 1_200L).action is DriftAction.AdjustSpeed)
    assertEquals(DriftAction.HoldNormalSpeed, compensator.evaluate(10_004L, 10_000.0, 1_400L).action)
  }

  @Test
  fun evaluate_performsHardSeekBeyondThresholdWithCooldown() {
    val compensator = DriftCompensator(hardSeekThresholdMs = 85.0, seekCooldownMs = 1_500L)
    assertEquals(DriftAction.HardSeek(10_000L), compensator.evaluate(10_200L, 10_000.0, 2_000L).action)
    assertTrue(compensator.evaluate(10_180L, 10_000.0, 2_400L).action is DriftAction.AdjustSpeed)
    assertEquals(DriftAction.HardSeek(10_000L), compensator.evaluate(10_180L, 10_000.0, 3_600L).action)
  }

  @Test
  fun playbackStateDto_computesExpectedPosition() {
    val state = PlaybackStateDto(trackId = "t1", isPlaying = true, anchorPositionMs = 5_000L, anchorServerTimeUs = 1_000_000L, generation = 1L)
    assertEquals(7_500.0, state.expectedPositionMs(serverTimeUs = 3_500_000L), 0.001)
  }
}
