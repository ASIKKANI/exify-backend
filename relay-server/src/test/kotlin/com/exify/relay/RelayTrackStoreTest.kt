package com.exify.relay

import com.exify.sync.sync.ChunkMath
import com.exify.sync.sync.TrackInfo
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RelayTrackStoreTest {

  @Test
  fun putChunk_verifiesSha256AndDeduplicatesByOriginalOrEncodedHash() {
    val tmpDir = Files.createTempDirectory("exify-relay-test").toFile()
    try {
      val store = RelayTrackStore(tmpDir)
      val c0 = ByteArray(65_536) { 0x11 }
      val c1 = ByteArray(12_000) { 0x22 }
      val h0 = ChunkMath.sha256Hex(c0)
      val h1 = ChunkMath.sha256Hex(c1)

      assertFalse(store.putChunk("track-1", 0, c0, "bad-hash"))
      assertTrue(store.putChunk("track-1", 0, c0, h0))
      assertTrue(store.putChunk("track-1", 1, c1, h1))

      val info =
        TrackInfo(
          id = "track-1",
          title = "Demo",
          durationMs = 45_000L,
          sizeBytes = (c0.size + c1.size).toLong(),
          originalSizeBytes = 900_000L,
          sha256 = "encoded-sha",
          originalSha256 = "orig-sha",
          mimeType = "audio/mp4",
          downloadPath = "/tracks/track-1",
          chunkSizeBytes = 65_536,
          chunkCount = 2,
          chunkHashes = listOf(h0, h1),
        )
      assertTrue(store.hasAllChunks(info))
      store.registerTrack(info)

      assertNotNull(store.findByHash("encoded-sha"))
      assertNotNull(store.findByHash("orig-sha"))
      assertNull(store.findByHash("missing-sha"))

      val slices = store.openSingleChunkStream(info, startByte = 60_000L, length = 10_000L)
      assertEquals(2, slices.size)
    } finally {
      tmpDir.deleteRecursively()
    }
  }
}
