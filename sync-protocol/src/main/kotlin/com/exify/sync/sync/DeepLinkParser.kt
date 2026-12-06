package com.exify.sync.sync

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class ParsedJamLink(
  val roomCode: String,
  val relayUrl: String?,
  val inviteOrigin: String?,
)

object DeepLinkParser {
  const val DEFAULT_INVITE_WEB_BASE_URL = "https://exify-backend-web-invite.vercel.app"
  const val DEFAULT_RELAY_URL = "https://exify-relay.onrender.com"

  fun parseJamUri(rawUri: String?): ParsedJamLink? {
    val trimmed = rawUri?.trim().orEmpty()
    if (trimmed.isEmpty()) return null

    val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
    val scheme = uri.scheme?.lowercase() ?: return null
    val host = uri.host?.lowercase().orEmpty()
    val pathSegments =
      uri.rawPath
        .orEmpty()
        .split('/')
        .filter { it.isNotBlank() }
        .map { decodeComponent(it) }

    val queryParams = parseQueryParams(uri.rawQuery)
    val roomFromQuery = queryParams["code"] ?: queryParams["room"]

    val roomCode =
      when (scheme) {
        "exify" -> {
          when {
            host == "jam" && pathSegments.isNotEmpty() -> pathSegments.first()
            host == "jam" && !roomFromQuery.isNullOrBlank() -> roomFromQuery
            pathSegments.size >= 2 && pathSegments[0].equals("jam", ignoreCase = true) ->
              pathSegments[1]
            else -> null
          }
        }
        "http", "https" -> {
          val jamIndex = pathSegments.indexOfFirst { it.equals("jam", ignoreCase = true) }
          when {
            jamIndex >= 0 && jamIndex + 1 < pathSegments.size -> pathSegments[jamIndex + 1]
            jamIndex >= 0 && !roomFromQuery.isNullOrBlank() -> roomFromQuery
            else -> null
          }
        }
        else -> null
      }?.trim()?.uppercase()?.takeIf { it.isNotBlank() } ?: return null

    val relayUrl =
      (queryParams["r"] ?: queryParams["relay"])
        ?.trim()
        ?.takeIf { it.isNotBlank() }

    val inviteOrigin =
      if ((scheme == "http" || scheme == "https") && !uri.rawAuthority.isNullOrBlank()) {
        "$scheme://${uri.rawAuthority.lowercase()}"
      } else {
        null
      }

    return ParsedJamLink(
      roomCode = roomCode,
      relayUrl = relayUrl,
      inviteOrigin = inviteOrigin,
    )
  }

  fun normalizeInviteWebBaseUrl(rawBaseUrl: String?): String {
    val trimmed = rawBaseUrl?.trim().orEmpty()
    if (trimmed.isEmpty()) return DEFAULT_INVITE_WEB_BASE_URL
    val withScheme =
      if (trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true)
      ) {
        trimmed
      } else {
        "https://$trimmed"
      }
    val uri = runCatching { URI(withScheme) }.getOrNull()
    val origin =
      if (uri != null && !uri.rawAuthority.isNullOrBlank() && !uri.scheme.isNullOrBlank()) {
        val cleanPath = uri.rawPath.orEmpty().trimEnd('/').removeSuffix("/jam")
        "${uri.scheme.lowercase()}://${uri.rawAuthority}$cleanPath"
      } else {
        withScheme.trimEnd('/').removeSuffix("/jam")
      }
    return origin.trimEnd('/')
  }

  fun buildShareInviteUrl(
    inviteWebBaseUrl: String?,
    roomCode: String,
    relayUrl: String?,
  ): String {
    val cleanBase = normalizeInviteWebBaseUrl(inviteWebBaseUrl)
    val cleanRoom = encodeComponent(roomCode.trim().uppercase())
    val base = "$cleanBase/jam/$cleanRoom"
    val cleanRelay = relayUrl?.trim()?.takeIf { it.isNotBlank() } ?: return base
    val normalizedRelay = cleanRelay.trimEnd('/')
    return if (cleanBase == DEFAULT_INVITE_WEB_BASE_URL &&
      normalizedRelay.equals(DEFAULT_RELAY_URL, ignoreCase = true)
    ) {
      base
    } else {
      "$base?r=${encodeComponent(cleanRelay)}"
    }
  }

  fun buildAppSchemeUri(roomCode: String, relayUrl: String?): String {
    val cleanRoom = encodeComponent(roomCode.trim().uppercase())
    val base = "exify://jam/$cleanRoom"
    val cleanRelay = relayUrl?.trim()?.takeIf { it.isNotBlank() } ?: return base
    return "$base?r=${encodeComponent(cleanRelay)}"
  }

  private fun parseQueryParams(rawQuery: String?): Map<String, String> {
    if (rawQuery.isNullOrBlank()) return emptyMap()
    val result = LinkedHashMap<String, String>()
    for (pair in rawQuery.split('&')) {
      if (pair.isBlank()) continue
      val idx = pair.indexOf('=')
      val key =
        if (idx >= 0) decodeComponent(pair.substring(0, idx)) else decodeComponent(pair)
      val value = if (idx >= 0) decodeComponent(pair.substring(idx + 1)) else ""
      if (key.isNotBlank()) {
        result[key] = value
      }
    }
    return result
  }

  private fun decodeComponent(value: String): String =
    runCatching { URLDecoder.decode(value, StandardCharsets.UTF_8) }.getOrDefault(value)

  private fun encodeComponent(value: String): String =
    URLEncoder.encode(value, StandardCharsets.UTF_8).replace("+", "%20")
}
