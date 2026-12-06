package com.exify.relay

import com.exify.sync.sync.ChunkMath
import com.exify.sync.sync.ControlAction
import com.exify.sync.sync.SyncJson
import com.exify.sync.sync.SyncPacket
import com.exify.sync.sync.TrackInfo
import java.net.ServerSocket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.net.http.WebSocket
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayEndToEndTest {

  @Test
  fun fullRelayFlow_chunkUploadCoverDeduplicationAndWebSocketSync() {
    val tmpDir = Files.createTempDirectory("exify-e2e-relay").toFile()
    val port = ServerSocket(0).use { it.localPort }
    val relay = ExifyRelayApp(storageDir = tmpDir)

    try {
      relay.start(port = port, wait = false)
      val http = HttpClient.newHttpClient()
      val base = "http://127.0.0.1:$port"

      // 1. Health check
      val health = http.send(HttpRequest.newBuilder(URI("$base/health")).GET().build(), HttpResponse.BodyHandlers.ofString())
      assertEquals(200, health.statusCode())

      // 2. Connect WebSocket client to room GLOBAL1
      val receivedPackets = CopyOnWriteArrayList<SyncPacket>()
      val opened = CompletableFuture<WebSocket>()
      val ws =
        http.newWebSocketBuilder()
          .buildAsync(
            URI("ws://127.0.0.1:$port/jam/GLOBAL1"),
            object : WebSocket.Listener {
              private val buf = StringBuilder()

              override fun onOpen(webSocket: WebSocket) {
                opened.complete(webSocket)
                webSocket.request(1)
              }

              override fun onText(webSocket: WebSocket, data: CharSequence, last: Boolean): CompletableFuture<*> {
                buf.append(data)
                if (last) {
                  val decoded = runCatching { SyncJson.decodeFromString(SyncPacket.serializer(), buf.toString()) }.getOrNull()
                  if (decoded != null) receivedPackets.add(decoded)
                  buf.setLength(0)
                }
                webSocket.request(1)
                return CompletableFuture.completedFuture(null)
              }
            },
          )
          .get(5, TimeUnit.SECONDS)

      val join = SyncJson.encodeToString(SyncPacket.serializer(), SyncPacket.JoinRoom("c1", "PhoneA", "GLOBAL1"))
      ws.sendText(join, true).get(5, TimeUnit.SECONDS)

      val ping = SyncJson.encodeToString(SyncPacket.serializer(), SyncPacket.ClockPing(seq = 1, t1ClientUs = 100_000L))
      ws.sendText(ping, true).get(5, TimeUnit.SECONDS)

      // 3. Upload 2 verified chunks + cover art + commit TrackInfo
      val chunk0 = ByteArray(65_536) { 0x3A }
      val chunk1 = ByteArray(1_024) { 0x5C }
      val h0 = ChunkMath.sha256Hex(chunk0)
      val h1 = ChunkMath.sha256Hex(chunk1)
      val coverBytes = byteArrayOf(1, 2, 3, 4, 5)

      listOf(chunk0 to h0, chunk1 to h1).forEachIndexed { idx, (bytes, sha) ->
        val put =
          HttpRequest.newBuilder(URI("$base/tracks/trk1/chunks/$idx"))
            .header("X-Chunk-Sha256", sha)
            .PUT(HttpRequest.BodyPublishers.ofByteArray(bytes))
            .build()
        assertEquals(200, http.send(put, HttpResponse.BodyHandlers.discarding()).statusCode())
      }

      val putCover =
        HttpRequest.newBuilder(URI("$base/tracks/trk1/cover"))
          .PUT(HttpRequest.BodyPublishers.ofByteArray(coverBytes))
          .build()
      assertEquals(200, http.send(putCover, HttpResponse.BodyHandlers.discarding()).statusCode())

      val info =
        TrackInfo(
          id = "trk1",
          title = "Global Test Track",
          durationMs = 30_000L,
          sizeBytes = (chunk0.size + chunk1.size).toLong(),
          originalSizeBytes = 250_000L,
          sha256 = "sha-enc-1",
          originalSha256 = "sha-orig-1",
          mimeType = "audio/mp4",
          downloadPath = "/tracks/trk1",
          chunkSizeBytes = 65_536,
          chunkCount = 2,
          chunkHashes = listOf(h0, h1),
          artist = "Sunmi",
          album = "Special",
          hasCoverArt = true,
        )
      val commitReq =
        HttpRequest.newBuilder(URI("$base/api/rooms/GLOBAL1/tracks/commit"))
          .header("Content-Type", "application/json")
          .POST(HttpRequest.BodyPublishers.ofString(SyncJson.encodeToString(TrackInfo.serializer(), info)))
          .build()
      assertEquals(200, http.send(commitReq, HttpResponse.BodyHandlers.ofString()).statusCode())

      // 4. Verify deduplication check finds the track by either encoded or original hash
      val dedupReq = HttpRequest.newBuilder(URI("$base/api/rooms/GLOBAL2/tracks/exists?sha=missing&originalSha=sha-orig-1")).GET().build()
      assertEquals(200, http.send(dedupReq, HttpResponse.BodyHandlers.ofString()).statusCode())

      // 5. Verify chunk & cover download + HTTP byte-range fetch
      val getChunk1 = http.send(HttpRequest.newBuilder(URI("$base/tracks/trk1/chunks/1")).GET().build(), HttpResponse.BodyHandlers.ofByteArray())
      assertEquals(200, getChunk1.statusCode())
      assertArrayEquals(chunk1, getChunk1.body())

      val getCover = http.send(HttpRequest.newBuilder(URI("$base/tracks/trk1/cover")).GET().build(), HttpResponse.BodyHandlers.ofByteArray())
      assertEquals(200, getCover.statusCode())
      assertArrayEquals(coverBytes, getCover.body())

      val getRange =
        http.send(
          HttpRequest.newBuilder(URI("$base/tracks/trk1"))
            .header("Range", "bytes=65536-65545")
            .GET()
            .build(),
          HttpResponse.BodyHandlers.ofByteArray(),
        )
      assertEquals(206, getRange.statusCode())
      assertEquals(10, getRange.body().size)

      // 6. Trigger PLAY over WebSocket and confirm ClockPong + playing RoomSnapshot arrived
      val playCmd = SyncJson.encodeToString(SyncPacket.serializer(), SyncPacket.ControlCommand(ControlAction.PLAY, trackId = "trk1"))
      ws.sendText(playCmd, true).get(5, TimeUnit.SECONDS)

      val deadline = System.currentTimeMillis() + 3_000L
      while (System.currentTimeMillis() < deadline) {
        val hasPong = receivedPackets.any { it is SyncPacket.ClockPong }
        val hasPlayingSnap =
          receivedPackets.any { it is SyncPacket.RoomSnapshot && it.playback.isPlaying && it.playback.trackId == "trk1" }
        if (hasPong && hasPlayingSnap) break
        Thread.sleep(50L)
      }

      assertTrue("Expected ClockPong", receivedPackets.any { it is SyncPacket.ClockPong })
      assertTrue(
        "Expected playing RoomSnapshot",
        receivedPackets.any { it is SyncPacket.RoomSnapshot && it.playback.isPlaying && it.playback.trackId == "trk1" },
      )
      ws.sendClose(WebSocket.NORMAL_CLOSURE, "done").get(2, TimeUnit.SECONDS)
    } finally {
      relay.stop()
      tmpDir.deleteRecursively()
    }
  }
}
