package com.exify.sync.sync

import org.junit.Assert.assertEquals
import org.junit.Test

class DataSaverPolicyTest {

  @Test
  fun effectivePreset_downgrades96kTo56kOnCellularWhenAutoEnabled() {
    assertEquals(
      CompressionPreset.SAVER_56,
      DataSaverPolicy.effectivePreset(CompressionPreset.STANDARD_96, autoCellularSaver = true, transportLabel = "5G/CELL"),
    )
    assertEquals(
      CompressionPreset.STANDARD_96,
      DataSaverPolicy.effectivePreset(CompressionPreset.STANDARD_96, autoCellularSaver = true, transportLabel = "WI-FI"),
    )
    assertEquals(
      CompressionPreset.ORIGINAL,
      DataSaverPolicy.effectivePreset(CompressionPreset.ORIGINAL, autoCellularSaver = true, transportLabel = "5G/CELL"),
    )
    assertEquals(
      CompressionPreset.STANDARD_96,
      DataSaverPolicy.effectivePreset(CompressionPreset.STANDARD_96, autoCellularSaver = false, transportLabel = "5G/CELL"),
    )
  }

  @Test
  fun lanPeerProbeCache_cachesReachableAndSkipsUnreachableUntilTtl() {
    val cache = LanPeerProbeCache(negativeTtlMs = 30_000L, positiveTtlMs = 60_000L)
    val url = "http://192.168.1.44:8766"

    assertEquals(
      LanPeerProbeCache.ProbeDecision.PROBE_REQUIRED,
      cache.shouldAttemptProbe(url, "peer-a", nowMs = 1_000L),
    )

    cache.recordResult(url, "peer-a", reachable = false, nowMs = 1_000L)
    assertEquals(
      LanPeerProbeCache.ProbeDecision.SKIP_UNREACHABLE,
      cache.shouldAttemptProbe(url, "peer-a", nowMs = 15_000L),
    )
    assertEquals(
      LanPeerProbeCache.ProbeDecision.PROBE_REQUIRED,
      cache.shouldAttemptProbe(url, "peer-a", nowMs = 32_000L),
    )

    cache.recordResult(url, "peer-a", reachable = true, nowMs = 32_000L)
    assertEquals(
      LanPeerProbeCache.ProbeDecision.TRUSTED_LAN,
      cache.shouldAttemptProbe(url, "peer-a", nowMs = 45_000L),
    )
    // Different peer ID at same LAN IP forces fresh identity check.
    assertEquals(
      LanPeerProbeCache.ProbeDecision.PROBE_REQUIRED,
      cache.shouldAttemptProbe(url, "peer-b", nowMs = 45_000L),
    )
  }
}
