package com.clerk.api.session

import com.auth0.android.jwt.JWT
import com.clerk.api.Clerk
import com.clerk.api.network.model.client.Client
import com.clerk.api.network.model.token.TokenResource
import com.clerk.api.organizations.Organization
import com.clerk.api.organizations.OrganizationMembership
import com.clerk.api.user.User
import io.mockk.every
import io.mockk.mockkConstructor
import io.mockk.unmockkConstructor
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SessionAuthorizationTest {
  @Before
  fun clearTokenCacheBefore() {
    SessionTokensCache.clear()
  }

  @After
  fun clearTokenCacheAfter() {
    SessionTokensCache.clear()
  }

  @Test
  fun `Clerk has delegates to the active session`() {
    val session =
      session(
        orgId = "org_123",
        orgRole = "org:admin",
        orgPermissions = listOf("org:sys_memberships:read"),
        features = "o:reservations,u:dashboard",
        plans = "u:plus",
      )
    try {
      Clerk.updateClient(clientWith(session))
      assertTrue(Clerk.has(plan = "plus"))
      assertTrue(Clerk.has(role = "org:admin"))
      assertFalse(Clerk.has(plan = "missing"))

      Clerk.updateClient(Client())
      assertFalse(Clerk.has(plan = "plus"))
      assertFalse(Clerk.has(role = "org:admin"))
      assertFalse(Clerk.has(reverification = ReverificationConfig.Lax))
    } finally {
      Clerk.updateClient(Client())
    }
  }

  @Test
  fun `Clerk has returns false for a pending session`() {
    val pendingSession =
      session(
          orgId = "org_123",
          orgRole = "org:admin",
          orgPermissions = listOf("org:sys_memberships:read"),
          features = "o:reservations,u:dashboard",
          plans = "u:plus",
        )
        .copy(status = Session.SessionStatus.PENDING)
    // The pending session's own claims would pass; Clerk.has must still treat it as signed out.
    assertTrue(pendingSession.checkAuthorization(plan = "plus"))
    try {
      Clerk.updateClient(clientWith(pendingSession))
      assertEquals(pendingSession, Clerk.session)
      assertFalse(Clerk.has(plan = "plus"))
      assertFalse(Clerk.has(role = "org:admin"))
      assertFalse(Clerk.has(permission = "org:sys_memberships:read"))
      assertFalse(Clerk.has(feature = "dashboard"))
      assertFalse(Clerk.has(reverification = ReverificationConfig.Lax))
    } finally {
      Clerk.updateClient(Client())
    }
  }

  @Test
  fun `parses features by scope`() {
    val session =
      session(
        orgId = "org_123",
        orgRole = "admin",
        orgPermissions = listOf("org:read"),
        features = "o:reservations,u:dashboard",
      )

    assertTrue(session.checkAuthorization(feature = "o:reservations"))
    assertTrue(session.checkAuthorization(feature = "org:reservations"))
    assertTrue(session.checkAuthorization(feature = "organization:reservations"))
    assertTrue(session.checkAuthorization(feature = "reservations"))
    assertTrue(session.checkAuthorization(feature = "u:dashboard"))
    assertTrue(session.checkAuthorization(feature = "user:dashboard"))
    assertTrue(session.checkAuthorization(feature = "dashboard"))
    assertFalse(session.checkAuthorization(feature = "lol:dashboard"))
  }

  @Test
  fun `fails when no dimension was requested`() {
    val session =
      session(
        orgId = "org_123",
        orgRole = "org:admin",
        orgPermissions = listOf("org:sys_profile:delete"),
        features = "o:premium",
        plans = "plus",
      )
    assertFalse(session.checkAuthorization())
  }

  @Test
  fun `fails permission and role when org context is missing`() {
    val session = session(orgId = null, features = "", plans = "")
    assertFalse(
      session.checkAuthorization(
        permission = "org:sys_profile:delete",
        reverification = ReverificationConfig.Strict,
      )
    )
    assertFalse(
      session.checkAuthorization(role = "org:admin", reverification = ReverificationConfig.Strict)
    )
  }

  @Test
  fun `fails reverification when factorVerificationAge is null`() {
    val session =
      session(
        orgId = "org_123",
        orgRole = "org:admin",
        orgPermissions = listOf("org:sys_profile:delete"),
        factorVerificationAge = null,
      )
    assertFalse(
      session.checkAuthorization(
        permission = "org:sys_profile:delete",
        reverification = ReverificationConfig.Strict,
      )
    )
  }

  @Test
  fun `fails when factorVerificationAge payload is malformed`() {
    val session = session(factorVerificationAge = listOf(0))
    assertFalse(session.checkAuthorization(reverification = ReverificationConfig.StrictMfa))
  }

  @Test
  fun `requires AND across billing and org`() {
    val session =
      session(
        orgId = "org_123",
        orgRole = "org:admin",
        orgPermissions = listOf("org:sys_memberships:read"),
        features = "o:reservations",
      )
    assertFalse(
      session.checkAuthorization(
        permission = "org:sys_profile:delete",
        feature = "org:reservations",
      )
    )
    assertTrue(
      session.checkAuthorization(
        permission = "org:sys_memberships:read",
        feature = "org:reservations",
      )
    )
  }

  @Test
  fun `requires AND within org when role and permission are requested`() {
    val session =
      session(
        orgId = "org_123",
        orgRole = "org:admin",
        orgPermissions = listOf("org:sys_memberships:read"),
      )
    assertFalse(
      session.checkAuthorization(role = "org:admin", permission = "org:sys_profile:delete")
    )
    assertTrue(
      session.checkAuthorization(role = "org:admin", permission = "org:sys_memberships:read")
    )
    assertFalse(
      session.checkAuthorization(role = "org:member", permission = "org:sys_memberships:read")
    )
  }

  @Test
  fun `requires AND within billing when feature and plan are requested`() {
    val session =
      session(
        orgId = "org_123",
        orgRole = "org:admin",
        orgPermissions = listOf("org:read"),
        features = "o:reservations",
        plans = "u:plus",
      )
    assertTrue(session.checkAuthorization(feature = "org:reservations", plan = "u:plus"))
    assertFalse(session.checkAuthorization(feature = "org:reservations", plan = "u:free"))
    assertFalse(session.checkAuthorization(feature = "org:missing", plan = "u:plus"))
  }

  @Test
  fun `fails feature check when features claim is missing or empty`() {
    val session =
      session(
        orgId = "org_123",
        orgRole = "org:admin",
        orgPermissions = listOf("org:read"),
        features = "",
      )
    assertFalse(session.checkAuthorization(feature = "org:premium"))
  }

  @Test
  fun `fails when token claims are missing`() {
    val session =
      session(orgId = "org_123", orgRole = "org:admin", orgPermissions = listOf("org:read"))
        .copy(lastActiveToken = null)
    assertFalse(session.checkAuthorization(feature = "reservations"))
    assertFalse(session.checkAuthorization(plan = "plus"))
  }

  @Test
  fun `requires AND across org and billing combos`() {
    val session =
      session(
        orgId = "org_123",
        orgRole = "org:admin",
        orgPermissions = listOf("org:sys_memberships:read"),
        features = "o:reservations",
        plans = "u:plus",
      )
    assertFalse(session.checkAuthorization(role = "org:admin", feature = "org:missing"))
    assertFalse(session.checkAuthorization(role = "org:admin", plan = "u:free"))
    assertTrue(session.checkAuthorization(role = "org:admin", feature = "org:reservations"))
  }

  @Test
  fun `fails missing features when reverification would pass`() {
    val session =
      session(
        orgId = "org_123",
        orgRole = "org:admin",
        orgPermissions = listOf("org:sys_profile:delete"),
        features = "",
      )
    assertFalse(
      session.checkAuthorization(
        feature = "org:premium",
        reverification = ReverificationConfig.Strict,
      )
    )
  }

  @Test
  fun `authorizes permission plus reverification when both match`() {
    val session =
      session(
        orgId = "org_123",
        orgRole = "org:admin",
        orgPermissions = listOf("org:sys_memberships:read"),
      )
    assertTrue(
      session.checkAuthorization(
        permission = "org:sys_memberships:read",
        reverification = ReverificationConfig.Strict,
      )
    )
  }

  @Test
  fun `authorizes every requested dimension when all three match`() {
    val session =
      session(
        orgId = "org_123",
        orgRole = "org:admin",
        orgPermissions = listOf("org:sys_memberships:read"),
        features = "o:reservations",
      )
    assertTrue(
      session.checkAuthorization(
        permission = "org:sys_memberships:read",
        feature = "org:reservations",
        reverification = ReverificationConfig.Strict,
      )
    )
  }

  @Test
  fun `authorizes strict_mfa via graceful downgrade when no second factor is enrolled`() {
    val session =
      session(
        orgId = "org_123",
        orgRole = "org:admin",
        orgPermissions = listOf("org:sys_memberships:read"),
        factorVerificationAge = listOf(0, -1),
      )
    assertTrue(
      session.checkAuthorization(
        permission = "org:sys_memberships:read",
        reverification = ReverificationConfig.StrictMfa,
      )
    )
  }

  @Test
  fun `fails permission plus reverification when no factors are enrolled`() {
    val session =
      session(
        orgId = "org_123",
        orgRole = "org:admin",
        orgPermissions = listOf("org:sys_memberships:read"),
        factorVerificationAge = listOf(-1, -1),
      )
    assertFalse(
      session.checkAuthorization(
        permission = "org:sys_memberships:read",
        reverification = ReverificationConfig.Strict,
      )
    )
  }

  @Test
  fun `fails reverification when config object is incomplete or out of range`() {
    val session =
      session(
        orgId = "org_123",
        orgRole = "org:admin",
        orgPermissions = listOf("org:sys_profile:delete"),
      )
    assertFalse(
      session.checkAuthorization(
        reverification =
          ReverificationConfig.Custom(
            level = SessionVerification.Level.MULTI_FACTOR,
            afterMinutes = 0,
          )
      )
    )
    assertFalse(
      session.checkAuthorization(
        reverification =
          ReverificationConfig.Custom(
            level = SessionVerification.Level.MULTI_FACTOR,
            afterMinutes = -1,
          )
      )
    )
    assertFalse(
      session.checkAuthorization(
        reverification =
          ReverificationConfig.Custom(level = SessionVerification.Level.UNKNOWN, afterMinutes = 10)
      )
    )
  }

  @Test
  fun `fails closed without userId`() {
    val session = session(features = "u:dashboard", plans = "u:plus").copy(user = null)
    assertFalse(session.checkAuthorization(feature = "dashboard"))
    assertFalse(session.checkAuthorization(plan = "plus"))
    assertFalse(session.checkAuthorization(reverification = ReverificationConfig.Strict))
  }

  @Test
  fun `splits features by scope including merged ou and uo`() {
    val (org, user) =
      SessionAuthorization.splitByScope("o:reservations,u:dashboard,ou:support-chat,uo:billing")
    assertEquals(listOf("reservations", "support-chat", "billing"), org)
    assertEquals(listOf("dashboard", "support-chat", "billing"), user)
  }

  @Test
  fun `feature check fails closed when a features claim element is missing a colon`() {
    val session = session(features = "reservations,o:sso")

    assertFalse(session.checkAuthorization(feature = "reservations"))
    assertFalse(session.checkAuthorization(feature = "sso"))
  }

  @Test
  fun `org scoped feature fails without active org claim`() {
    val session = session(orgId = null, features = "u:dashboard")
    assertFalse(session.checkAuthorization(feature = "o:dashboard"))
    assertTrue(session.checkAuthorization(feature = "u:dashboard"))
  }

  @Test
  fun `role check prefixes org`() {
    val session =
      session(
        orgId = "org_123",
        orgRole = "admin",
        orgPermissions = listOf("org:sys_memberships:read"),
      )
    assertTrue(session.checkAuthorization(role = "org:admin"))
    assertTrue(session.checkAuthorization(role = "admin"))
    assertFalse(session.checkAuthorization(role = "org:member"))
  }

  @Test
  fun `reads fea and pla from last active token`() {
    val session =
      session(
        orgId = "org_123",
        orgRole = "org:admin",
        features = "o:sso,u:dashboard",
        plans = "u:pro",
      )
    assertTrue(session.checkAuthorization(feature = "sso"))
    assertTrue(session.checkAuthorization(plan = "pro"))
    assertFalse(session.checkAuthorization(feature = "missing"))
    assertFalse(session.checkAuthorization(plan = "free"))
  }

  @Test
  fun `fails org-scoped feature when snapshot token belongs to another organization`() {
    val session =
      session(
          orgId = "org_b",
          orgRole = "org:admin",
          orgPermissions = listOf("org:read"),
          features = "o:feature_b",
        )
        .copy(
          lastActiveToken =
            TokenResource(jwt = jwtWithClaims(fea = "o:feature_a", pla = null, orgId = "org_a"))
        )

    assertFalse(session.checkAuthorization(feature = "o:feature_a"))
    assertFalse(session.checkAuthorization(feature = "o:feature_b"))
  }

  @Test
  fun `uses freshest matching cache token after an organization switch`() {
    val session =
      session(orgId = "org_b", orgRole = "org:admin", orgPermissions = listOf("org:read"))
        .copy(
          lastActiveToken =
            TokenResource(
              jwt =
                jwtWithClaims(
                  fea = "o:feature_a",
                  pla = null,
                  orgId = "org_a",
                  issuedAtSeconds = System.currentTimeMillis() / 1_000 - 120,
                )
            )
        )
    SessionTokensCache.storeIfFresher(
      session.tokenCacheKey(null),
      TokenResource(
        jwt =
          jwtWithClaims(
            fea = "o:feature_b",
            pla = null,
            orgId = "org_b",
            issuedAtSeconds = System.currentTimeMillis() / 1_000,
          )
      ),
    )

    assertTrue(session.checkAuthorization(feature = "o:feature_b"))
    assertFalse(session.checkAuthorization(feature = "o:feature_a"))
  }

  @Test
  fun `fails Strict when matching token without fva ages the session snapshot`() {
    val session =
      session(
          orgId = "org_123",
          orgRole = "org:admin",
          orgPermissions = listOf("org:sys_memberships:read"),
          factorVerificationAge = listOf(0, 0),
        )
        .copy(
          lastActiveToken =
            TokenResource(
              jwt =
                jwtWithClaims(
                  fea = null,
                  pla = null,
                  orgId = "org_123",
                  issuedAtSeconds = System.currentTimeMillis() / 1_000 - 11 * 60,
                )
            )
        )

    assertFalse(session.checkAuthorization(reverification = ReverificationConfig.Strict))
  }

  @Test
  fun `fails Strict when matching token fva ages past ten minutes without a Client refresh`() {
    val session =
      session(
          orgId = "org_123",
          orgRole = "org:admin",
          orgPermissions = listOf("org:sys_memberships:read"),
          factorVerificationAge = listOf(0, 0),
        )
        .copy(
          lastActiveToken =
            TokenResource(
              jwt =
                jwtWithClaims(
                  fea = null,
                  pla = null,
                  orgId = "org_123",
                  fva = listOf(0, 0),
                  issuedAtSeconds = System.currentTimeMillis() / 1_000 - 11 * 60,
                )
            )
        )

    assertFalse(session.checkAuthorization(reverification = ReverificationConfig.Strict))
  }

  @Test
  fun `has on a cached token does the same work on every call`() {
    val session =
      session(
        orgId = "org_123",
        orgRole = "org:admin",
        orgPermissions = listOf("org:sys_memberships:read"),
        features = "o:reservations,u:dashboard",
        plans = "u:plus",
      )
    val claimReads = AtomicInteger()
    mockkConstructor(JWT::class)
    try {
      every { anyConstructed<JWT>().getClaim(any()) } answers
        {
          claimReads.incrementAndGet()
          callOriginal()
        }

      assertTrue(session.checkAuthorization(plan = "plus"))
      val claimReadsPerCall = claimReads.getAndSet(0)
      repeat(REPEATED_CALLS) { assertTrue(session.checkAuthorization(plan = "plus")) }

      assertTrue(claimReadsPerCall > 0)
      assertEquals(claimReadsPerCall * REPEATED_CALLS, claimReads.get())
      assertEquals(0, SessionTokensCache.size)
    } finally {
      unmockkConstructor(JWT::class)
    }
  }

  @Test
  fun `a one-minute requirement is met only at the second the token was issued`() {
    val oneMinute = ReverificationConfig.Custom(SessionVerification.Level.FIRST_FACTOR, 1)

    assertTrue(isMet(oneMinute, fva = listOf(0, -1), millisSinceIssue = 0))
    assertFalse(isMet(oneMinute, fva = listOf(0, -1), millisSinceIssue = 1_000))
    assertTrue(
      isMet(
        oneMinute,
        fva = listOf(0, -1),
        millisSinceIssue = 59_000,
        estimate = FactorAgeEstimate.ROUNDED_DOWN,
      )
    )
  }

  @Test
  fun `a requirement is met while the oldest possible age is within it`() {
    val tenMinutes = ReverificationConfig.Custom(SessionVerification.Level.FIRST_FACTOR, 10)

    assertTrue(isMet(tenMinutes, fva = listOf(5, -1), millisSinceIssue = 240_000))
    assertFalse(isMet(tenMinutes, fva = listOf(5, -1), millisSinceIssue = 240_500))
    assertTrue(
      isMet(
        tenMinutes,
        fva = listOf(5, -1),
        millisSinceIssue = 299_000,
        estimate = FactorAgeEstimate.ROUNDED_DOWN,
      )
    )
  }

  @Test
  fun `a token issued after the device's now is still at least its fva old`() {
    val oneMinute = ReverificationConfig.Custom(SessionVerification.Level.FIRST_FACTOR, 1)

    assertFalse(isMet(oneMinute, fva = listOf(1, -1), millisSinceIssue = -120_000))
  }

  @Test
  fun `a factor that was never verified stays unverified as the token ages`() {
    val secondFactorInThreeMinutes =
      ReverificationConfig.Custom(SessionVerification.Level.SECOND_FACTOR, 3)

    assertFalse(isMet(secondFactorInThreeMinutes, fva = listOf(5, -1), millisSinceIssue = 1_000))
  }

  @Test
  fun `a token without an issue time meets no requirement at the oldest possible age`() {
    val session =
      session()
        .copy(
          lastActiveToken =
            TokenResource(jwt = jwtWithClaims(fea = null, pla = null, fva = listOf(0, 0)))
        )

    assertFalse(
      session.checkAuthorization(ReverificationConfig.Strict, FactorAgeEstimate.OLDEST_POSSIBLE)
    )
    assertTrue(session.checkAuthorization(reverification = ReverificationConfig.Strict))
  }

  @Test
  fun `no token meets no requirement at the oldest possible age`() {
    val session = session(factorVerificationAge = listOf(0, 0))

    assertFalse(
      session.checkAuthorization(ReverificationConfig.Strict, FactorAgeEstimate.OLDEST_POSSIBLE)
    )
    assertTrue(session.checkAuthorization(reverification = ReverificationConfig.Strict))
  }

  private fun isMet(
    reverification: ReverificationConfig,
    fva: List<Int>,
    millisSinceIssue: Long,
    estimate: FactorAgeEstimate = FactorAgeEstimate.OLDEST_POSSIBLE,
  ): Boolean {
    val session =
      session(factorVerificationAge = fva)
        .copy(
          lastActiveToken =
            TokenResource(
              jwt =
                jwtWithClaims(
                  fea = null,
                  pla = null,
                  fva = fva,
                  issuedAtSeconds = ISSUED_AT_MILLIS / 1_000,
                )
            )
        )
    return SessionAuthorization.evaluate(
      session = session,
      params = CheckAuthorizationParams(reverification = reverification),
      factorAge = estimate,
      nowMillis = ISSUED_AT_MILLIS + millisSinceIssue,
    )
  }
}

private const val REPEATED_CALLS = 100
private const val ISSUED_AT_MILLIS = 1_800_000_000_000L

private fun clientWith(session: Session): Client =
  Client(id = "client_123", sessions = listOf(session), lastActiveSessionId = session.id)

@Suppress("DEPRECATION")
private fun session(
  userId: String = "user_123",
  orgId: String? = null,
  orgRole: String? = null,
  orgPermissions: List<String>? = null,
  features: String? = null,
  plans: String? = null,
  factorVerificationAge: List<Int>? = listOf(0, 0),
): Session {
  return Session(
    id = "sess_123",
    status = Session.SessionStatus.ACTIVE,
    expireAt = 0L,
    lastActiveAt = 0L,
    lastActiveOrganizationId = orgId,
    user = user(id = userId, orgId = orgId, role = orgRole, permissions = orgPermissions),
    factorVerificationAge = factorVerificationAge,
    createdAt = 0L,
    updatedAt = 0L,
    lastActiveToken =
      if (features != null || plans != null) {
        TokenResource(jwt = jwtWithClaims(fea = features, pla = plans, orgId = orgId))
      } else {
        null
      },
  )
}

@Suppress("DEPRECATION")
private fun user(id: String, orgId: String?, role: String?, permissions: List<String>?): User {
  return User(
    id = id,
    hasImage = false,
    imageUrl = "https://example.com/user.png",
    organizationMemberships =
      if (orgId != null) {
        listOf(membership(orgId = orgId, role = role ?: "org:member", permissions = permissions))
      } else {
        emptyList()
      },
    passkeys = emptyList(),
    passwordEnabled = true,
    phoneNumbers = emptyList(),
    totpEnabled = false,
    twoFactorEnabled = false,
    updatedAt = 1_000,
  )
}

private fun membership(
  orgId: String,
  role: String,
  permissions: List<String>?,
): OrganizationMembership {
  return OrganizationMembership(
    id = "orgmem_123",
    publicMetadata = JsonObject(emptyMap()),
    role = role,
    roleName = "Member",
    permissions = permissions,
    organization = organization(orgId),
    createdAt = 1_000,
    updatedAt = 1_000,
  )
}

private fun organization(id: String): Organization {
  return Organization(
    id = id,
    name = "Org",
    slug = "org",
    imageUrl = "https://example.com/$id.png",
    maxAllowedMemberships = 5,
    adminDeleteEnabled = true,
    createdAt = 1_000,
    updatedAt = 1_000,
    publicMetadata = JsonObject(emptyMap()),
  )
}

private fun jwtWithClaims(
  fea: String?,
  pla: String?,
  sid: String = "sess_123",
  orgId: String? = null,
  fva: List<Int>? = null,
  issuedAtSeconds: Long? = null,
): String {
  val payload = buildJsonObject {
    put("sid", sid)
    orgId?.let { put("org_id", it) }
    fea?.let { put("fea", it) }
    pla?.let { put("pla", it) }
    fva?.let { put("fva", buildJsonArray { it.forEach(::add) }) }
    issuedAtSeconds?.let { put("iat", it) }
    put("exp", 4000000000)
  }
    .toString()
  val header = """{"alg":"none","typ":"JWT"}"""
  return "${encode(header)}.${encode(payload)}.sig"
}

private fun encode(value: String): String =
  Base64.getUrlEncoder().withoutPadding().encodeToString(value.toByteArray(StandardCharsets.UTF_8))
