package com.exify.sync.sync

/**
 * Phase 4 bandwidth-optimization helpers:
 * - Resolves effective compression preset when Auto Cellular Saver is enabled.
 * - Tracks per-peer LAN reachability TTLs so stale/remote-house 192.168.x.x addresses are skipped
 *   in 0 ms after one fast probe failure instead of stalling chunk downloads.
 */
object DataSaverPolicy {
  fun effectivePreset(
    selected: CompressionPreset,
    autoCellularSaver: Boolean,
    transportLabel: String,
  ): CompressionPreset {
    if (!autoCellularSaver) return selected
    return if (transportLabel == "5G/CELL" && selected == CompressionPreset.STANDARD_96) {
      CompressionPreset.SAVER_56
    } else {
      selected
    }
  }
}

class LanPeerProbeCache(
  private val negativeTtlMs: Long = 60_000L,
  private val positiveTtlMs: Long = 120_000L,
) {
  private data class Entry(
    val verifiedPeerId: String,
    val reachable: Boolean,
    val expiresAtMs: Long,
  )

  private val entries = HashMap<String, Entry>()

  @Synchronized
  fun shouldAttemptProbe(lanUrl: String, peerId: String, nowMs: Long): ProbeDecision {
    val existing = entries[lanUrl] ?: return ProbeDecision.PROBE_REQUIRED
    if (nowMs >= existing.expiresAtMs || existing.verifiedPeerId != peerId) {
      entries.remove(lanUrl)
      return ProbeDecision.PROBE_REQUIRED
    }
    return if (existing.reachable) ProbeDecision.TRUSTED_LAN else ProbeDecision.SKIP_UNREACHABLE
  }

  @Synchronized
  fun recordResult(lanUrl: String, peerId: String, reachable: Boolean, nowMs: Long) {
    val ttl = if (reachable) positiveTtlMs else negativeTtlMs
    entries[lanUrl] = Entry(verifiedPeerId = peerId, reachable = reachable, expiresAtMs = nowMs + ttl)
  }

  @Synchronized
  fun clear() {
    entries.clear()
  }

  enum class ProbeDecision {
    PROBE_REQUIRED,
    TRUSTED_LAN,
    SKIP_UNREACHABLE,
  }
}
