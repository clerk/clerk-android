package com.clerk.detekt

import dev.detekt.test.lint
import org.junit.Assert.assertEquals
import org.junit.Test

class DroppedErrorCauseTest {
  private val rule = DroppedErrorCause()

  @Test
  fun `flags failures and exceptions built without the caught exception`() {
    val findings =
      rule.lint(
        """
        fun a(): ClerkResult<Unit, ClerkErrorResponse> =
          try { load() } catch (e: IOException) { ClerkResult.apiFailure(ClerkErrorResponse()) }

        fun b() {
          try { load() } catch (e: IllegalStateException) { throw ClerkException("failed") }
        }
        """
          .trimIndent()
      )

    assertEquals(2, findings.size)
  }

  @Test
  fun `allows failures that keep the caught exception`() {
    val findings =
      rule.lint(
        """
        fun a(): ClerkResult<Unit, ClerkErrorResponse> =
          try { load() } catch (e: IOException) { ClerkResult.unknownFailure(e) }

        fun b() {
          try { load() } catch (e: IllegalStateException) { throw ClerkException("failed", e) }
          try { load() } catch (e: CancellationException) { throw e }
          try { load() } catch (e: IOException) { log("ignored") }
          try { load() } catch (_: IOException) { throw ClerkException("failed") }
        }
        """
          .trimIndent()
      )

    assertEquals(0, findings.size)
  }
}
