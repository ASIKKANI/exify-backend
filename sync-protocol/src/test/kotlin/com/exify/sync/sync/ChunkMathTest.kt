package com.exify.sync.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChunkMathTest {

  @Test
  fun chunkCountAndOffsets_coverExactByteBoundaries() {
    val total = 150_000L
    val chunkSize = 65_536
    assertEquals(3, ChunkMath.chunkCountFor(total, chunkSize))
    assertEquals(0L, ChunkMath.chunkOffset(0, chunkSize))
    assertEquals(65_536, ChunkMath.chunkLength(0, total, chunkSize))
    assertEquals(65_536L, ChunkMath.chunkOffset(1, chunkSize))
    assertEquals(65_536, ChunkMath.chunkLength(1, total, chunkSize))
    assertEquals(131_072L, ChunkMath.chunkOffset(2, chunkSize))
    assertEquals(18_928, ChunkMath.chunkLength(2, total, chunkSize))
    assertEquals(1, ChunkMath.chunkIndexForOffset(70_000L, chunkSize))
  }

  @Test
  fun trackInfo_computesSavingsPercent() {
    val info =
      TrackInfo(
        id = "t1",
        title = "Song",
        durationMs = 240_000L,
        sizeBytes = 2_000_000L,
        originalSizeBytes = 10_000_000L,
        sha256 = "abc",
        originalSha256 = "def",
        mimeType = "audio/mp4",
        downloadPath = "/tracks/t1",
      )
    assertEquals(8_000_000L, info.savedBytes)
    assertEquals(80, info.savedPercent)
    assertTrue(info.chunkCount > 0)
  }
}
