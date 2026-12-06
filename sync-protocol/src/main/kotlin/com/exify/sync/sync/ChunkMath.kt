package com.exify.sync.sync

import java.security.MessageDigest

/**
 * Shared chunk sizing and byte-range calculation utilities for reliable, SHA-256-verified
 * progressive audio streaming and pre-downloading.
 */
object ChunkMath {
  /** 64 KB per chunk (~5.3 seconds of 96 kbps AAC/Opus audio). */
  const val DEFAULT_CHUNK_SIZE = 65_536

  /** Number of initial chunks required before fast-start playback begins (~128 KB). */
  const val FAST_START_CHUNKS = 2

  fun chunkCountFor(totalBytes: Long, chunkSizeBytes: Int = DEFAULT_CHUNK_SIZE): Int {
    if (totalBytes <= 0L || chunkSizeBytes <= 0) return 0
    return ((totalBytes + chunkSizeBytes - 1L) / chunkSizeBytes).toInt()
  }

  fun chunkOffset(chunkIndex: Int, chunkSizeBytes: Int = DEFAULT_CHUNK_SIZE): Long {
    require(chunkIndex >= 0) { "chunkIndex must be non-negative" }
    return chunkIndex.toLong() * chunkSizeBytes.toLong()
  }

  fun chunkLength(
    chunkIndex: Int,
    totalBytes: Long,
    chunkSizeBytes: Int = DEFAULT_CHUNK_SIZE,
  ): Int {
    val start = chunkOffset(chunkIndex, chunkSizeBytes)
    if (start >= totalBytes) return 0
    return minOf(chunkSizeBytes.toLong(), totalBytes - start).toInt()
  }

  fun chunkIndexForOffset(byteOffset: Long, chunkSizeBytes: Int = DEFAULT_CHUNK_SIZE): Int {
    require(byteOffset >= 0L) { "byteOffset must be non-negative" }
    return (byteOffset / chunkSizeBytes.toLong()).toInt()
  }

  fun sha256Hex(bytes: ByteArray, length: Int = bytes.size): String {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(bytes, 0, length)
    return digest.digest().joinToString("") { "%02x".format(it) }
  }
}
