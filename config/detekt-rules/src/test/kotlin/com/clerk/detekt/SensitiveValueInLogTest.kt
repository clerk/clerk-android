package com.clerk.detekt

import dev.detekt.test.lint
import org.junit.Assert.assertEquals
import org.junit.Test

class SensitiveValueInLogTest {
  private val rule = SensitiveValueInLog()

  @Test
  fun `flags tokens, session IDs, and redirect URIs in log calls`() {
    val findings =
      rule.lint(
        """
        fun a(session: Session, token: String, redirectUri: Uri, sessionId: String) {
          ClerkLogger.d("Refreshing token for session: ${'$'}{session.id}")
          ClerkLogger.w("Token: ${'$'}token")
          ClerkLog.i("Redirecting to ${'$'}redirectUri")
          Log.e("Clerk", "Failed for " + sessionId)
          ClerkLogger.d("JWT ${'$'}{result.value.jwt}")
        }
        """
          .trimIndent()
      )

    assertEquals(
      listOf("session.id", "token", "redirectUri", "sessionId", "result.value.jwt"),
      findings.map { it.message.substringAfter('\'').substringBefore('\'') },
    )
  }

  @Test
  fun `flags values appended after a sanitized URI`() {
    val findings =
      rule.lint(
        """
        fun a(redirectUri: Uri, token: String) {
          ClerkLogger.d(SafeUriLog.describe(redirectUri).plus(token))
        }
        """
          .trimIndent()
      )

    assertEquals(
      listOf("token"),
      findings.map { it.message.substringAfter('\'').substringBefore('\'') },
    )
  }

  @Test
  fun `allows redacted values and unrelated names`() {
    val findings =
      rule.lint(
        """
        fun a(session: Session, token: String, redirectUri: Uri, client: Client) {
          ClerkLogger.d("Client synced: ${'$'}{client.id}")
          ClerkLogger.d("Redirect: ${'$'}{SafeUriLog.describe(redirectUri)}")
          ClerkLogger.d("Token length ${'$'}{token.length}, type ${'$'}{token::class.simpleName}")
          ClerkLogger.d("Result: ${'$'}{tokenResult.logSummary}")
          ClerkLogger.e("Failed: ${'$'}{e.message}")
        }
        """
          .trimIndent()
      )

    assertEquals(emptyList<String>(), findings.map { it.message })
  }

  @Test
  fun `ignores calls that are not logging`() {
    val findings =
      rule.lint(
        """
        fun a(token: String, session: Session) {
          cache.d(token)
          Clerk.removeInvalidatedSession(session.id)
        }
        """
          .trimIndent()
      )

    assertEquals(0, findings.size)
  }
}
