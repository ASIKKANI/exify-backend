package com.exify.sync.sync

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToLong
import kotlin.math.sqrt

data class ClockSyncSnapshot(
  val isSynced: Boolean = false,
  val offsetMs: Double = 0.0,
  val minRttMs: Double = 0.0,
  val jitterMs: Double = 0.0,
  val skewPpm: Double = 0.0,
  val sampleCount: Int = 0,
)

/**
 * Estimates the offset and drift between the local monotonic clock and the room server's
 * monotonic clock using 4-timestamp NTP exchanges, min-RTT filtering (to reject cellular/Wi-Fi
 * queuing spikes), and adaptive Kalman-like smoothing.
 */
class ClockSyncEngine(
  private val windowSize: Int = 16,
  private val bestSamplesCount: Int = 4,
) {
  private data class Sample(
    val clientMidUs: Long,
    val rttUs: Long,
    val offsetUs: Long,
  )

  private val samples = ArrayDeque<Sample>()
  private var hasEstimate = false
  private var estimatedOffsetUs = 0.0
  private var estimatedSkewRate = 0.0
  private var lastAnchorClientUs = 0L
  private var totalSamples = 0

  @Synchronized
  fun reset() {
    samples.clear()
    hasEstimate = false
    estimatedOffsetUs = 0.0
    estimatedSkewRate = 0.0
    lastAnchorClientUs = 0L
    totalSamples = 0
  }

  @Synchronized
  fun onPong(
    t1ClientUs: Long,
    t2ServerUs: Long,
    t3ServerUs: Long,
    t4ClientUs: Long,
  ): ClockSyncSnapshot {
    val totalElapsedUs = t4ClientUs - t1ClientUs
    val serverProcessingUs = (t3ServerUs - t2ServerUs).coerceAtLeast(0L)
    if (totalElapsedUs < 0L) return snapshot()

    val rttUs = (totalElapsedUs - serverProcessingUs).coerceAtLeast(0L)
    val rawOffsetUs = ((t2ServerUs - t1ClientUs) + (t3ServerUs - t4ClientUs)) / 2L
    val clientMidUs = t1ClientUs + totalElapsedUs / 2L

    samples.addLast(Sample(clientMidUs = clientMidUs, rttUs = rttUs, offsetUs = rawOffsetUs))
    while (samples.size > windowSize) {
      samples.removeFirst()
    }
    totalSamples++

    val bestSamples = samples.sortedBy { it.rttUs }.take(bestSamplesCount)
    val bestWeightSum = bestSamples.sumOf { 1.0 / max(it.rttUs, 200L).toDouble() }
    val filteredTargetOffsetUs =
      bestSamples.sumOf { it.offsetUs * (1.0 / max(it.rttUs, 200L).toDouble()) } / bestWeightSum

    if (!hasEstimate) {
      estimatedOffsetUs = filteredTargetOffsetUs
      estimatedSkewRate = 0.0
      lastAnchorClientUs = clientMidUs
      hasEstimate = true
    } else {
      val dtUs = (clientMidUs - lastAnchorClientUs).coerceAtLeast(1L)
      val predictedOffsetUs = estimatedOffsetUs + estimatedSkewRate * dtUs
      val minWindowRttUs = bestSamples.first().rttUs

      val gain =
        when {
          totalSamples <= 5 -> 0.55
          rttUs <= minWindowRttUs * 1.35 + 1_500L -> 0.22
          else -> 0.05
        }

      val residualUs = filteredTargetOffsetUs - predictedOffsetUs
      estimatedOffsetUs = predictedOffsetUs + gain * residualUs

      if (dtUs >= 5_000_000L && rttUs <= minWindowRttUs * 1.5 + 2_000L) {
        val instantSkew = (residualUs / dtUs.toDouble()).coerceIn(-0.0005, 0.0005)
        estimatedSkewRate = (estimatedSkewRate * 0.85 + instantSkew * 0.15).coerceIn(-0.0005, 0.0005)
      }
      lastAnchorClientUs = clientMidUs
    }

    return snapshot()
  }

  @Synchronized
  fun toServerTimeUs(localClientUs: Long): Long {
    if (!hasEstimate) return localClientUs
    val dtUs = localClientUs - lastAnchorClientUs
    val offset = estimatedOffsetUs + estimatedSkewRate * dtUs
    return localClientUs + offset.roundToLong()
  }

  @Synchronized
  fun snapshot(): ClockSyncSnapshot {
    if (!hasEstimate || samples.isEmpty()) {
      return ClockSyncSnapshot()
    }
    val minRttUs = samples.minOf { it.rttUs }
    val meanOffset = samples.map { it.offsetUs.toDouble() }.average()
    val variance =
      samples.map {
        val d = it.offsetUs - meanOffset
        d * d
      }.average()
    val jitterUs = sqrt(variance)
    return ClockSyncSnapshot(
      isSynced = totalSamples >= 3,
      offsetMs = estimatedOffsetUs / 1_000.0,
      minRttMs = minRttUs / 1_000.0,
      jitterMs = jitterUs / 1_000.0,
      skewPpm = estimatedSkewRate * 1_000_000.0,
      sampleCount = totalSamples,
    )
  }

  @Synchronized
  fun hasValidEstimate(): Boolean = hasEstimate && abs(estimatedOffsetUs) < 3_600_000_000_000.0
}
