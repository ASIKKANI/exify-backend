package com.exify.sync.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DeepLinkParserTest {
  @Test
  fun `parses custom exify scheme link with encoded relay`() {
    val parsed =
      DeepLinkParser.parseJamUri(
        "exify://jam/exf-593?r=https%3A%2F%2Fexify-relay.onrender.com",
      )
    assertEquals(
      ParsedJamLink(
        roomCode = "EXF-593",
        relayUrl = "https://exify-relay.onrender.com",
        inviteOrigin = null,
      ),
      parsed,
    )
  }

  @Test
  fun `parses https vercel app link and preserves invite origin`() {
    val parsed =
      DeepLinkParser.parseJamUri(
        "https://my-exify.vercel.app/jam/EXF-912/?relay=wss%3A%2F%2Fexify.fly.dev%2Fws",
      )
    assertEquals(
      ParsedJamLink(
        roomCode = "EXF-912",
        relayUrl = "wss://exify.fly.dev/ws",
        inviteOrigin = "https://my-exify.vercel.app",
      ),
      parsed,
    )
  }

  @Test
  fun `parses query param room code fallback`() {
    val parsed =
      DeepLinkParser.parseJamUri("https://exify-jam.vercel.app/jam?code=abc-123")
    assertEquals(
      ParsedJamLink(
        roomCode = "ABC-123",
        relayUrl = null,
        inviteOrigin = "https://exify-jam.vercel.app",
      ),
      parsed,
    )
  }

  @Test
  fun `returns null for unrelated urls`() {
    assertNull(DeepLinkParser.parseJamUri("https://exify-jam.vercel.app/"))
    assertNull(DeepLinkParser.parseJamUri("not a valid uri"))
    assertNull(DeepLinkParser.parseJamUri(null))
  }

  @Test
  fun `builds short share invite url when using default endpoints`() {
    val shareUrl =
      DeepLinkParser.buildShareInviteUrl(
        inviteWebBaseUrl = DeepLinkParser.DEFAULT_INVITE_WEB_BASE_URL,
        roomCode = "exf-593",
        relayUrl = DeepLinkParser.DEFAULT_RELAY_URL,
      )
    assertEquals(
      "https://exify-backend-web-invite.vercel.app/jam/EXF-593",
      shareUrl,
    )
  }

  @Test
  fun `builds share invite url with query param for custom endpoints`() {
    val shareUrl =
      DeepLinkParser.buildShareInviteUrl(
        inviteWebBaseUrl = "exify-team.vercel.app/jam/",
        roomCode = "exf-404",
        relayUrl = "https://exify-relay.onrender.com",
      )
    assertEquals(
      "https://exify-team.vercel.app/jam/EXF-404?r=https%3A%2F%2Fexify-relay.onrender.com",
      shareUrl,
    )
  }
}
