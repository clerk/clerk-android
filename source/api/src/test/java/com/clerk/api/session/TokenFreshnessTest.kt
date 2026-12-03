package com.clerk.api.session

import com.clerk.api.network.model.token.TokenResource
import java.nio.charset.StandardCharsets
import java.util.Base64
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class TokenFreshnessTest {
  @After
  fun tearDown() {
    SessionTokensCache.clear()
  }

  @Test
  fun `keeps token with higher origin issued at`() {
    val existing = token(originIssuedAt = 200, issuedAt = 200)
    val incoming = token(originIssuedAt = 100, issuedAt = 300)

    val result = TokenFreshness.pickFreshest(existing, incoming)

    assertEquals(existing, result)
  }

  @Test
  fun `uses issued at to break equal origin issued at`() {
    val existing = token(originIssuedAt = 200, issuedAt = 300)
    val incoming = token(originIssuedAt = 200, issuedAt = 400)

    val result = TokenFreshness.pickFreshest(existing, incoming)

    assertEquals(incoming, result)
  }

  @Test
  fun `replaces an expired existing token`() {
    val existing = token(originIssuedAt = 300, issuedAt = 300, expiresAt = 900)
    val incoming = token(originIssuedAt = 100, issuedAt = 100, expiresAt = 2_000)

    val result = TokenFreshness.pickFreshest(existing, incoming, nowMillis = 1_000_000)

    assertEquals(incoming, result)
  }

  @Test
  fun `accepts incoming token when organization changes`() {
    val existing = token(organizationId = "org_one", originIssuedAt = 300, issuedAt = 300)
    val incoming = token(organizationId = "org_two", originIssuedAt = 100, issuedAt = 100)

    val result = TokenFreshness.pickFreshest(existing, incoming)

    assertEquals(incoming, result)
  }

  @Test
  fun `keeps decodable existing token when incoming cannot be decoded`() {
    val existing = token(originIssuedAt = 100, issuedAt = 100)
    val incoming = TokenResource("malformed")

    val result = TokenFreshness.pickFreshest(existing, incoming)

    assertEquals(existing, result)
  }

  @Test
  fun `malformed token does not match session context`() {
    assertFalse(TokenFreshness.matches(TokenResource("malformed"), "session", null))
  }

  @Test
  fun `token without session id does not match session context`() {
    val token = token(sessionId = null, originIssuedAt = 100, issuedAt = 100)

    assertFalse(TokenFreshness.matches(token, "session", null))
  }

  @Test
  fun `cache cannot be rolled back by a stale response`() {
    val cacheKey = "session-organization-"
    val stale = token(originIssuedAt = 100, issuedAt = 100, signature = "stale")
    val fresh = token(originIssuedAt = 200, issuedAt = 200, signature = "fresh")

    val firstStore = SessionTokensCache.storeIfFresher(cacheKey, fresh)
    val staleStore = SessionTokensCache.storeIfFresher(cacheKey, stale)
    val duplicateStore = SessionTokensCache.storeIfFresher(cacheKey, fresh)

    assertTrue(firstStore.didChangeCanonicalToken)
    assertFalse(staleStore.didChangeCanonicalToken)
    assertFalse(duplicateStore.didChangeCanonicalToken)
    assertEquals(fresh, SessionTokensCache.getToken(cacheKey))
  }

  @Test
  fun `hydration preserves canonical token on a timestamp tie`() {
    val cacheKey = "session-organization-"
    val canonical = token(originIssuedAt = 100, issuedAt = 100, signature = "canonical")
    val snapshot = token(originIssuedAt = 100, issuedAt = 100, signature = "snapshot")
    SessionTokensCache.setToken(cacheKey, canonical)

    SessionTokensCache.hydrate(cacheKey, snapshot)

    assertEquals(canonical, SessionTokensCache.getToken(cacheKey))
  }

  private fun token(
    sessionId: String? = "session",
    organizationId: String? = null,
    originIssuedAt: Long?,
    issuedAt: Long,
    expiresAt: Long = 4_000_000_000,
    signature: String = "signature",
  ): TokenResource {
    val header = buildJsonObject {
      put("alg", "none")
      put("typ", "JWT")
      originIssuedAt?.let { put("oiat", it) }
    }
      .toString()
    val payload = buildJsonObject {
      sessionId?.let { put("sid", it) }
      put("iat", issuedAt)
      put("exp", expiresAt)
      organizationId?.let { put("org_id", it) }
    }
      .toString()
    return TokenResource("${encode(header)}.${encode(payload)}.$signature")
  }

  private fun encode(value: String): String =
    Base64.getUrlEncoder()
      .withoutPadding()
      .encodeToString(value.toByteArray(StandardCharsets.UTF_8))
}
