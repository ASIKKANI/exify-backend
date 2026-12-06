package com.exify.relay

import com.exify.sync.sync.ChunkMath
import com.exify.sync.sync.ControlAction
import com.exify.sync.sync.PeerTelemetryDto
import com.exify.sync.sync.PlaybackStateDto
import com.exify.sync.sync.SyncJson
import com.exify.sync.sync.SyncPacket
import com.exify.sync.sync.TrackInfo
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.install
import io.ktor.server.cio.CIO
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.receiveText
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondOutputStream
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.put
import io.ktor.server.routing.routing
import io.ktor.server.websocket.WebSockets
import io.ktor.server.websocket.webSocket
import io.ktor.utils.io.jvm.javaio.toInputStream
import io.ktor.websocket.DefaultWebSocketSession
import io.ktor.websocket.Frame
import io.ktor.websocket.readText
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

private const val START_PREROLL_US = 900_000L
private const val SEEK_PREROLL_US = 550_000L
private const val ROOM_TTL_MS = 6L * 60L * 60L * 1000L

class RelayRoom(val roomCode: String) {
  val mutex = Mutex()
  val sessions = ConcurrentHashMap<DefaultWebSocketSession, String>()
  val peers = ConcurrentHashMap<String, PeerTelemetryDto>()
  val tracks = CopyOnWriteArrayList<TrackInfo>()
  var hostName: String = "Global Relay"
  var playback = PlaybackStateDto()
  @Volatile var lastActiveWallMs: Long = System.currentTimeMillis()

  fun touch() {
    lastActiveWallMs = System.currentTimeMillis()
  }
}

class RelayTrackStore(private val rootDir: File) {
  private val tracksBySha = ConcurrentHashMap<String, TrackInfo>()
  private val tracksById = ConcurrentHashMap<String, TrackInfo>()

  init {
    rootDir.mkdirs()
  }

  fun findByHash(sha: String): TrackInfo? {
    val hit = tracksBySha[sha] ?: return null
    return if (hasAllChunks(hit)) hit else null
  }

  fun getTrack(trackId: String): TrackInfo? = tracksById[trackId]

  fun putChunk(trackId: String, chunkIndex: Int, bytes: ByteArray, expectedSha256: String?): Boolean {
    if (!expectedSha256.isNullOrBlank()) {
      val actual = ChunkMath.sha256Hex(bytes)
      if (!actual.equals(expectedSha256, ignoreCase = true)) {
        return false
      }
    }
    val dir = File(rootDir, sanitizeId(trackId)).apply { mkdirs() }
    val chunkFile = File(dir, "chunk_$chunkIndex.bin")
    chunkFile.writeBytes(bytes)
    return true
  }

  fun putCover(trackId: String, bytes: ByteArray) {
    val dir = File(rootDir, sanitizeId(trackId)).apply { mkdirs() }
    File(dir, "cover.jpg").writeBytes(bytes)
  }

  fun getCover(trackId: String): File? {
    val file = File(File(rootDir, sanitizeId(trackId)), "cover.jpg")
    return file.takeIf { it.exists() && it.length() > 0L }
  }

  fun getChunk(trackId: String, chunkIndex: Int): File? {
    val file = File(File(rootDir, sanitizeId(trackId)), "chunk_$chunkIndex.bin")
    return file.takeIf { it.exists() }
  }

  fun registerTrack(track: TrackInfo) {
    tracksById[track.id] = track
    if (track.sha256.isNotBlank()) tracksBySha[track.sha256] = track
    if (track.originalSha256.isNotBlank()) tracksBySha[track.originalSha256] = track
  }

  fun hasAllChunks(track: TrackInfo): Boolean {
    if (track.chunkCount <= 0) return false
    val dir = File(rootDir, sanitizeId(track.id))
    for (idx in 0 until track.chunkCount) {
      if (!File(dir, "chunk_$idx.bin").exists()) return false
    }
    return true
  }

  fun openSingleChunkStream(track: TrackInfo, startByte: Long, length: Long): List<Pair<File, LongRange>> {
    val dir = File(rootDir, sanitizeId(track.id))
    val slices = mutableListOf<Pair<File, LongRange>>()
    var pos = startByte
    var remaining = length
    while (remaining > 0L) {
      val idx = ChunkMath.chunkIndexForOffset(pos, track.chunkSizeBytes)
      val chunkFile = File(dir, "chunk_$idx.bin")
      if (!chunkFile.exists()) break
      val offsetInChunk = pos - ChunkMath.chunkOffset(idx, track.chunkSizeBytes)
      val availInChunk = (chunkFile.length() - offsetInChunk).coerceAtLeast(0L)
      if (availInChunk <= 0L) break
      val take = minOf(remaining, availInChunk)
      slices.add(chunkFile to (offsetInChunk until (offsetInChunk + take)))
      pos += take
      remaining -= take
    }
    return slices
  }

  fun purgeUnusedTracks(activeTrackIds: Set<String>) {
    val cutoff = System.currentTimeMillis() - ROOM_TTL_MS
    rootDir.listFiles()?.forEach { dir ->
      if (dir.isDirectory && dir.name !in activeTrackIds && dir.lastModified() < cutoff) {
        dir.deleteRecursively()
      }
    }
  }

  private fun sanitizeId(id: String): String = id.replace(Regex("[^a-zA-Z0-9_-]"), "_")
}

class ExifyRelayApp(
  storageDir: File = File("relay_data"),
) {
  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val rooms = ConcurrentHashMap<String, RelayRoom>()
  val trackStore = RelayTrackStore(File(storageDir, "tracks"))

  private var serverInstance: io.ktor.server.engine.EmbeddedServer<*, *>? = null
  private var reaperJob: kotlinx.coroutines.Job? = null

  fun nowServerUs(): Long = System.nanoTime() / 1_000L

  fun stop() {
    reaperJob?.cancel()
    reaperJob = null
    runCatching { serverInstance?.stop(150L, 400L) }
    serverInstance = null
  }

  fun start(port: Int = System.getenv("PORT")?.toIntOrNull() ?: 8765, wait: Boolean = true) {
    startReaperAndAutoAdvanceLoop()
    serverInstance =
      embeddedServer(CIO, port = port, host = "0.0.0.0") {
      install(WebSockets)

      routing {
        get("/") {
          call.respondText("exify-relay ok", ContentType.Text.Plain)
        }

        get("/health") {
          call.respondText("exify-relay ok", ContentType.Text.Plain)
        }

        get("/api/rooms/{roomCode}/tracks/exists") {
          val roomCode = normalizeRoomCode(call.parameters["roomCode"])
          val sha = call.request.queryParameters["sha"].orEmpty()
          val origSha = call.request.queryParameters["originalSha"].orEmpty()
          val hit =
            trackStore.findByHash(sha)
              ?: origSha.takeIf { it.isNotBlank() }?.let { trackStore.findByHash(it) }

          if (hit == null) {
            call.respond(HttpStatusCode.NotFound, "Not cached")
            return@get
          }
          val room = getOrCreateRoom(roomCode)
          addTrackToRoom(room, hit, selectIfIdle = false)
          call.respondText(
            SyncJson.encodeToString(TrackInfo.serializer(), hit),
            ContentType.Application.Json,
            HttpStatusCode.OK,
          )
        }

        put("/tracks/{id}/chunks/{index}") {
          val id = call.parameters["id"].orEmpty()
          val idx = call.parameters["index"]?.toIntOrNull()
          if (id.isBlank() || idx == null || idx < 0) {
            call.respond(HttpStatusCode.BadRequest, "Invalid track or chunk index")
            return@put
          }
          val expectedSha = call.request.headers["X-Chunk-Sha256"]
          val bytes = call.receiveChannel().toInputStream().readBytes()
          if (!trackStore.putChunk(id, idx, bytes, expectedSha)) {
            call.respond(HttpStatusCode.BadRequest, "Chunk SHA-256 mismatch")
            return@put
          }
          call.respondText("ok", ContentType.Text.Plain, HttpStatusCode.OK)
        }

        post("/api/rooms/{roomCode}/tracks/commit") {
          val roomCode = normalizeRoomCode(call.parameters["roomCode"])
          val track = runCatching {
            SyncJson.decodeFromString(TrackInfo.serializer(), call.receiveText())
          }.getOrNull() ?: return@post call.respond(HttpStatusCode.BadRequest, "Invalid TrackInfo JSON")

          if (!trackStore.hasAllChunks(track)) {
            call.respond(HttpStatusCode.BadRequest, "Missing chunks on relay")
            return@post
          }
          trackStore.registerTrack(track)
          val room = getOrCreateRoom(roomCode)
          addTrackToRoom(room, track, selectIfIdle = true)
          call.respondText("committed", ContentType.Text.Plain, HttpStatusCode.OK)
        }

        // Phase 1 single-POST upload compatibility (auto-slices into 64 KB chunks).
        post("/tracks") {
          val id = call.request.headers["X-Track-Id"]?.takeIf { it.isNotBlank() }
            ?: return@post call.respond(HttpStatusCode.BadRequest, "Missing X-Track-Id")
          val roomCode = normalizeRoomCode(call.request.headers["X-Room-Code"])
          val title = call.request.headers["X-Track-Title"] ?: "Shared Track"
          val durationMs = call.request.headers["X-Track-Duration"]?.toLongOrNull() ?: 0L
          val sha256 = call.request.headers["X-Track-Sha256"].orEmpty()
          val mimeType = call.request.headers["X-Track-Mime"] ?: "audio/mpeg"

          val tempFile = File.createTempFile("relay_up_", ".tmp")
          try {
            call.receiveChannel().toInputStream().use { input ->
              FileOutputStream(tempFile).use { out -> input.copyTo(out) }
            }
            val chunkHashes = mutableListOf<String>()
            val buf = ByteArray(ChunkMath.DEFAULT_CHUNK_SIZE)
            var idx = 0
            tempFile.inputStream().use { input ->
              while (true) {
                var readTotal = 0
                while (readTotal < buf.size) {
                  val r = input.read(buf, readTotal, buf.size - readTotal)
                  if (r <= 0) break
                  readTotal += r
                }
                if (readTotal <= 0) break
                val slice = if (readTotal == buf.size) buf else buf.copyOf(readTotal)
                val cSha = ChunkMath.sha256Hex(slice)
                chunkHashes.add(cSha)
                trackStore.putChunk(id, idx++, slice, cSha)
              }
            }
            val info =
              TrackInfo(
                id = id,
                title = title,
                durationMs = durationMs,
                sizeBytes = tempFile.length(),
                sha256 = sha256,
                mimeType = mimeType,
                downloadPath = "/tracks/$id",
                chunkSizeBytes = ChunkMath.DEFAULT_CHUNK_SIZE,
                chunkCount = chunkHashes.size,
                chunkHashes = chunkHashes,
              )
            trackStore.registerTrack(info)
            addTrackToRoom(getOrCreateRoom(roomCode), info, selectIfIdle = true)
            call.respondText("uploaded", ContentType.Text.Plain, HttpStatusCode.OK)
          } finally {
            if (tempFile.exists()) tempFile.delete()
          }
        }

        get("/tracks/{id}/chunks/{index}") {
          val id = call.parameters["id"].orEmpty()
          val idx = call.parameters["index"]?.toIntOrNull()
          val chunkFile = if (idx != null && idx >= 0) trackStore.getChunk(id, idx) else null
          if (chunkFile == null) {
            call.respond(HttpStatusCode.NotFound, "Chunk not found")
            return@get
          }
          val bytes = chunkFile.readBytes()
          call.response.header("X-Chunk-Sha256", ChunkMath.sha256Hex(bytes))
          call.respondBytes(bytes, ContentType.Application.OctetStream, HttpStatusCode.OK)
        }

        put("/tracks/{id}/cover") {
          val id = call.parameters["id"].orEmpty()
          if (id.isBlank()) {
            call.respond(HttpStatusCode.BadRequest, "Missing track id")
            return@put
          }
          val bytes = call.receiveChannel().toInputStream().readBytes()
          if (bytes.isNotEmpty() && bytes.size <= 2 * 1024 * 1024) {
            trackStore.putCover(id, bytes)
          }
          call.respondText("ok", ContentType.Text.Plain)
        }

        get("/tracks/{id}/cover") {
          val id = call.parameters["id"].orEmpty()
          val coverFile = trackStore.getCover(id)
          if (coverFile == null) {
            call.respond(HttpStatusCode.NotFound, "Cover not found")
            return@get
          }
          call.respondBytes(coverFile.readBytes(), ContentType.Image.JPEG, HttpStatusCode.OK)
        }

        get("/tracks/{id}") {
          val id = call.parameters["id"].orEmpty()
          val track = trackStore.getTrack(id)
          if (track == null || !trackStore.hasAllChunks(track)) {
            call.respond(HttpStatusCode.NotFound, "Track not found")
            return@get
          }
          val fileLen = track.sizeBytes
          val rangeHeader = call.request.headers[HttpHeaders.Range]
          val contentType = runCatching { ContentType.parse(track.mimeType) }.getOrDefault(ContentType.Audio.Any)
          call.response.header(HttpHeaders.AcceptRanges, "bytes")

          val (start, end, status) =
            if (rangeHeader != null && rangeHeader.startsWith("bytes=")) {
              val parts = rangeHeader.removePrefix("bytes=").split("-", limit = 2)
              val s = parts.getOrNull(0)?.toLongOrNull() ?: 0L
              val e = (parts.getOrNull(1)?.toLongOrNull() ?: (fileLen - 1L)).coerceAtMost(fileLen - 1L)
              if (s < 0L || s > e || s >= fileLen) {
                call.response.header(HttpHeaders.ContentRange, "bytes */$fileLen")
                call.respond(HttpStatusCode.RequestedRangeNotSatisfiable)
                return@get
              }
              call.response.header(HttpHeaders.ContentRange, "bytes $s-$e/$fileLen")
              Triple(s, e, HttpStatusCode.PartialContent)
            } else {
              Triple(0L, fileLen - 1L, HttpStatusCode.OK)
            }

          val len = end - start + 1L
          call.response.header(HttpHeaders.ContentLength, len.toString())
          val slices = trackStore.openSingleChunkStream(track, start, len)
          call.respondOutputStream(contentType = contentType, status = status) {
            val buf = ByteArray(16 * 1024)
            for ((file, range) in slices) {
              file.inputStream().use { input ->
                if (range.first > 0L) input.skip(range.first)
                var rem = range.last - range.first + 1L
                while (rem > 0L) {
                  val r = input.read(buf, 0, minOf(buf.size.toLong(), rem).toInt())
                  if (r <= 0) break
                  write(buf, 0, r)
                  rem -= r
                }
              }
            }
          }
        }

        webSocket("/jam/{roomCode?}") {
          val roomCode = normalizeRoomCode(call.parameters["roomCode"])
          val room = getOrCreateRoom(roomCode)
          var registeredClientId: String? = null
          try {
            for (frame in incoming) {
              if (frame !is Frame.Text) continue
              val packet = runCatching { SyncJson.decodeFromString<SyncPacket>(frame.readText()) }.getOrNull()
                ?: continue
              room.touch()
              when (packet) {
                is SyncPacket.ClockPing -> {
                  val t2 = nowServerUs()
                  val t3 = nowServerUs()
                  val pong = SyncPacket.ClockPong(packet.seq, packet.t1ClientUs, t2, t3)
                  send(Frame.Text(SyncJson.encodeToString(SyncPacket.serializer(), pong)))
                }

                is SyncPacket.JoinRoom -> {
                  registeredClientId = packet.clientId
                  room.sessions[this] = packet.clientId
                  room.peers[packet.clientId] =
                    PeerTelemetryDto(clientId = packet.clientId, displayName = packet.displayName, status = "Joined")
                  broadcastRoom(room)
                }

                is SyncPacket.ControlCommand -> {
                  handleCommand(room, packet)
                }

                is SyncPacket.ClientTelemetry -> {
                  room.peers[packet.clientId] =
                    PeerTelemetryDto(
                      clientId = packet.clientId,
                      displayName = packet.displayName,
                      driftMs = packet.driftMs,
                      minRttMs = packet.minRttMs,
                      playbackSpeed = packet.playbackSpeed,
                      status = packet.status,
                      cachedTrackIds = packet.cachedTrackIds,
                      trackProgressPct = packet.trackProgressPct,
                      lanBaseUrl = packet.lanBaseUrl,
                    )
                  broadcastRoom(room)
                }

                else -> Unit
              }
            }
          } finally {
            room.sessions.remove(this)
            registeredClientId?.let { room.peers.remove(it) }
            scope.launch { broadcastRoom(room) }
          }
        }
      }
    }.start(wait = wait)
  }

  private fun getOrCreateRoom(roomCode: String): RelayRoom =
    rooms.computeIfAbsent(roomCode) { RelayRoom(it) }.also { it.touch() }

  private suspend fun addTrackToRoom(room: RelayRoom, track: TrackInfo, selectIfIdle: Boolean) {
    room.mutex.withLock {
      if (room.tracks.none { it.id == track.id }) {
        room.tracks.add(track)
      }
      if (selectIfIdle && room.playback.trackId == null) {
        room.playback = room.playback.copy(trackId = track.id, anchorPositionMs = 0L, generation = room.playback.generation + 1)
      }
    }
    broadcastRoom(room)
  }

  private suspend fun handleCommand(room: RelayRoom, cmd: SyncPacket.ControlCommand) {
    room.mutex.withLock {
      val nowUs = nowServerUs()
      val currentPos = room.playback.expectedPositionMs(nowUs).toLong().coerceAtLeast(0L)
      when (cmd.action) {
        ControlAction.PLAY -> {
          val trackId = cmd.trackId ?: room.playback.trackId ?: room.tracks.firstOrNull()?.id
          if (trackId != null) {
            val pos = if (cmd.positionMs > 0L) cmd.positionMs else currentPos
            room.playback =
              PlaybackStateDto(
                trackId = trackId,
                isPlaying = true,
                anchorPositionMs = pos,
                anchorServerTimeUs = nowUs + START_PREROLL_US,
                generation = room.playback.generation + 1,
              )
          }
        }

        ControlAction.PAUSE -> {
          room.playback =
            room.playback.copy(
              isPlaying = false,
              anchorPositionMs = currentPos,
              anchorServerTimeUs = nowUs,
              generation = room.playback.generation + 1,
            )
        }

        ControlAction.SEEK -> {
          room.playback =
            room.playback.copy(
              anchorPositionMs = cmd.positionMs.coerceAtLeast(0L),
              anchorServerTimeUs = if (room.playback.isPlaying) nowUs + SEEK_PREROLL_US else nowUs,
              generation = room.playback.generation + 1,
            )
        }

        ControlAction.SELECT_TRACK -> {
          val target = cmd.trackId?.takeIf { id -> room.tracks.any { it.id == id } } ?: return@withLock
          room.playback =
            PlaybackStateDto(
              trackId = target,
              isPlaying = true,
              anchorPositionMs = 0L,
              anchorServerTimeUs = nowUs + START_PREROLL_US,
              generation = room.playback.generation + 1,
            )
        }

        ControlAction.NEXT_TRACK -> {
          advanceRoomTrackLocked(room, nowUs, autoPlay = room.playback.isPlaying, step = 1)
        }

        ControlAction.PREVIOUS_TRACK -> {
          advanceRoomTrackLocked(room, nowUs, autoPlay = room.playback.isPlaying, step = -1)
        }

        ControlAction.REMOVE_TRACK -> {
          val targetId = cmd.trackId ?: return@withLock
          if (room.tracks.size > 1 && room.playback.trackId != targetId) {
            room.tracks.removeAll { it.id == targetId }
          }
        }
      }
    }
    broadcastRoom(room)
  }

  private fun advanceRoomTrackLocked(room: RelayRoom, nowUs: Long, autoPlay: Boolean, step: Int = 1) {
    if (room.tracks.isEmpty()) return
    val idx = room.tracks.indexOfFirst { it.id == room.playback.trackId }
    val size = room.tracks.size
    val nextIdx = if (idx < 0) 0 else ((idx + step) % size + size) % size
    val nextTrack = room.tracks[nextIdx]
    room.playback =
      PlaybackStateDto(
        trackId = nextTrack.id,
        isPlaying = autoPlay,
        anchorPositionMs = 0L,
        anchorServerTimeUs = if (autoPlay) nowUs + 450_000L else nowUs,
        generation = room.playback.generation + 1,
      )
  }

  private suspend fun broadcastRoom(room: RelayRoom) {
    val snapshot =
      room.mutex.withLock {
        SyncPacket.RoomSnapshot(
          roomCode = room.roomCode,
          hostName = room.hostName,
          serverTimeUs = nowServerUs(),
          playback = room.playback,
          tracks = room.tracks.toList(),
          peers = room.peers.values.sortedBy { it.displayName },
        )
      }
    val payload = SyncJson.encodeToString(SyncPacket.serializer(), snapshot)
    for (session in room.sessions.keys.toList()) {
      runCatching { session.send(Frame.Text(payload)) }
        .onFailure { room.sessions.remove(session) }
    }
  }

  private fun startReaperAndAutoAdvanceLoop() {
    reaperJob?.cancel()
    reaperJob =
      scope.launch {
      var reaperTick = 0
      while (isActive) {
        delay(250L)
        for (room in rooms.values) {
          var advanced = false
          room.mutex.withLock {
            val active = room.tracks.firstOrNull { it.id == room.playback.trackId }
            if (room.playback.isPlaying && active != null && active.durationMs > 0L) {
              val nowUs = nowServerUs()
              if (room.playback.expectedPositionMs(nowUs) >= active.durationMs - 50.0) {
                advanceRoomTrackLocked(room, nowUs, autoPlay = true)
                advanced = true
              }
            }
          }
          if (advanced) broadcastRoom(room)
        }

        reaperTick++
        if (reaperTick >= 240 * 15) { // ~every 15 minutes
          reaperTick = 0
          val cutoff = System.currentTimeMillis() - ROOM_TTL_MS
          rooms.entries.removeIf { (_, r) -> r.sessions.isEmpty() && r.lastActiveWallMs < cutoff }
          val activeIds = rooms.values.flatMap { it.tracks.map { t -> t.id } }.toSet()
          trackStore.purgeUnusedTracks(activeIds)
        }
      }
    }
  }

  private fun normalizeRoomCode(raw: String?): String {
    val clean = raw?.trim()?.uppercase()?.replace(Regex("[^A-Z0-9_-]"), "").orEmpty()
    return clean.ifBlank { "DEFAULT" }
  }
}

fun main() {
  val port = System.getenv("PORT")?.toIntOrNull() ?: 8765
  println("Starting Exify Global Relay Server on 0.0.0.0:$port ...")
  ExifyRelayApp().start(port = port, wait = true)
}
