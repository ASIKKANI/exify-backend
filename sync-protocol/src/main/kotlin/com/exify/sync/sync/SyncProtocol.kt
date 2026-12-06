package com.exify.sync.sync

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

val SyncJson: Json = Json {
  ignoreUnknownKeys = true
  encodeDefaults = true
}

@Serializable
enum class CompressionPreset(val bitrateBps: Int, val shortLabel: String) {
  STANDARD_96(96_000, "96K STD"),
  SAVER_56(56_000, "56K SAVER"),
  ORIGINAL(0, "RAW"),
}

@Serializable
enum class ControlAction {
  PLAY,
  PAUSE,
  SEEK,
  SELECT_TRACK,
  NEXT_TRACK,
  PREVIOUS_TRACK,
  REMOVE_TRACK,
}

@Serializable
data class TrackInfo(
  val id: String,
  val title: String,
  val durationMs: Long,
  val sizeBytes: Long,
  val originalSizeBytes: Long = sizeBytes,
  val sha256: String,
  val originalSha256: String = sha256,
  val mimeType: String,
  val downloadPath: String,
  val chunkSizeBytes: Int = ChunkMath.DEFAULT_CHUNK_SIZE,
  val chunkCount: Int = ChunkMath.chunkCountFor(sizeBytes, chunkSizeBytes),
  val chunkHashes: List<String> = emptyList(),
  val codecLabel: String = "",
  val artist: String = "",
  val album: String = "",
  val hasCoverArt: Boolean = false,
) {
  val savedBytes: Long
    get() = (originalSizeBytes - sizeBytes).coerceAtLeast(0L)

  val savedPercent: Int
    get() =
      if (originalSizeBytes > 0L && sizeBytes < originalSizeBytes) {
        (((originalSizeBytes - sizeBytes) * 100.0) / originalSizeBytes).toInt()
      } else {
        0
      }
}

@Serializable
data class PlaybackStateDto(
  val trackId: String? = null,
  val isPlaying: Boolean = false,
  val anchorPositionMs: Long = 0L,
  val anchorServerTimeUs: Long = 0L,
  val generation: Long = 0L,
) {
  /** Computes expected track position in milliseconds at [serverTimeUs]. */
  fun expectedPositionMs(serverTimeUs: Long): Double {
    if (!isPlaying || trackId == null) {
      return anchorPositionMs.toDouble()
    }
    val elapsedMs = (serverTimeUs - anchorServerTimeUs) / 1_000.0
    return (anchorPositionMs + elapsedMs).coerceAtLeast(0.0)
  }
}

@Serializable
data class PeerTelemetryDto(
  val clientId: String,
  val displayName: String,
  val driftMs: Double = 0.0,
  val minRttMs: Double = 0.0,
  val playbackSpeed: Float = 1.0f,
  val status: String = "Connecting",
  val cachedTrackIds: Set<String> = emptySet(),
  val trackProgressPct: Map<String, Int> = emptyMap(),
  val lanBaseUrl: String? = null,
)

@Serializable
sealed interface SyncPacket {
  @Serializable
  @SerialName("join")
  data class JoinRoom(
    val clientId: String,
    val displayName: String,
    val roomCode: String = "DEFAULT",
  ) : SyncPacket

  @Serializable
  @SerialName("ping")
  data class ClockPing(
    val seq: Int,
    val t1ClientUs: Long,
  ) : SyncPacket

  @Serializable
  @SerialName("pong")
  data class ClockPong(
    val seq: Int,
    val t1ClientUs: Long,
    val t2ServerUs: Long,
    val t3ServerUs: Long,
  ) : SyncPacket

  @Serializable
  @SerialName("snapshot")
  data class RoomSnapshot(
    val roomCode: String,
    val hostName: String,
    val serverTimeUs: Long,
    val playback: PlaybackStateDto,
    val tracks: List<TrackInfo>,
    val peers: List<PeerTelemetryDto>,
  ) : SyncPacket

  @Serializable
  @SerialName("command")
  data class ControlCommand(
    val action: ControlAction,
    val trackId: String? = null,
    val positionMs: Long = 0L,
  ) : SyncPacket

  @Serializable
  @SerialName("telemetry")
  data class ClientTelemetry(
    val clientId: String,
    val displayName: String,
    val driftMs: Double,
    val minRttMs: Double,
    val playbackSpeed: Float,
    val status: String,
    val cachedTrackIds: Set<String>,
    val trackProgressPct: Map<String, Int> = emptyMap(),
    val lanBaseUrl: String? = null,
  ) : SyncPacket

  @Serializable
  @SerialName("error")
  data class ErrorMessage(
    val message: String,
  ) : SyncPacket
}
