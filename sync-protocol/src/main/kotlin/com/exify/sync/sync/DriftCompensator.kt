package com.exify.sync.sync

import kotlin.math.abs

sealed interface DriftAction {
  data object HoldNormalSpeed : DriftAction

  data class AdjustSpeed(val speed: Float) : DriftAction

  data class HardSeek(val targetPositionMs: Long) : DriftAction
}

data class DriftDecision(
  val driftMs: Double,
  val expectedPositionMs: Double,
  val action: DriftAction,
)

/**
 * Implements Adaptive Media Playout (AMP) drift compensation with deadband hysteresis.
 */
class DriftCompensator(
  private val deadbandMs: Double = 15.0,
  private val hysteresisExitMs: Double = 6.0,
  private val hardSeekThresholdMs: Double = 120.0,
  private val maxSpeedDelta: Float = 0.035f,
  private val proportionalGain: Double = 0.00055,
  private val seekCooldownMs: Long = 1_800L,
) {
  private var activelyCorrecting = false
  private var lastSeekMonoMs = -seekCooldownMs

  fun reset() {
    activelyCorrecting = false
    lastSeekMonoMs = -seekCooldownMs
  }

  fun evaluate(
    actualPositionMs: Long,
    expectedPositionMs: Double,
    nowMonoMs: Long,
  ): DriftDecision {
    val driftMs = actualPositionMs - expectedPositionMs
    val absDrift = abs(driftMs)

    if (absDrift >= hardSeekThresholdMs) {
      activelyCorrecting = false
      if (nowMonoMs - lastSeekMonoMs >= seekCooldownMs) {
        lastSeekMonoMs = nowMonoMs
        return DriftDecision(
          driftMs = driftMs,
          expectedPositionMs = expectedPositionMs,
          action = DriftAction.HardSeek(expectedPositionMs.toLong().coerceAtLeast(0L)),
        )
      }
      return DriftDecision(
        driftMs = driftMs,
        expectedPositionMs = expectedPositionMs,
        action = DriftAction.AdjustSpeed(computeSpeed(driftMs)),
      )
    }

    val exitThreshold = if (activelyCorrecting) hysteresisExitMs else deadbandMs
    if (absDrift <= exitThreshold) {
      activelyCorrecting = false
      return DriftDecision(
        driftMs = driftMs,
        expectedPositionMs = expectedPositionMs,
        action = DriftAction.HoldNormalSpeed,
      )
    }

    activelyCorrecting = true
    return DriftDecision(
      driftMs = driftMs,
      expectedPositionMs = expectedPositionMs,
      action = DriftAction.AdjustSpeed(computeSpeed(driftMs)),
    )
  }

  private fun computeSpeed(driftMs: Double): Float {
    val delta = (-driftMs * proportionalGain).toFloat()
      .coerceIn(-maxSpeedDelta, maxSpeedDelta)
    val minimumNudge = 0.004f
    val clampedDelta =
      if (abs(delta) < minimumNudge) {
        if (driftMs > 0) -minimumNudge else minimumNudge
      } else {
        delta
      }
    return 1.0f + clampedDelta
  }
}
