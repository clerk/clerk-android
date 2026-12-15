package com.clerk.api

import com.clerk.api.session.SessionTokenFetcher
import io.mockk.unmockkAll
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

/**
 * Clears the [Clerk] singleton's client, session and token state around each test, so a test that
 * publishes a client or fences a session cannot leak it into the tests that run after it.
 */
class ClerkStateResetRule : TestRule {
  override fun apply(base: Statement, description: Description): Statement =
    object : Statement() {
      override fun evaluate() {
        resetClerkState()
        try {
          base.evaluate()
        } finally {
          unmockkAll()
          resetClerkState()
        }
      }
    }

  private fun resetClerkState() {
    Clerk.stateStore.reset()
    SessionTokenFetcher.shared.reset()
    SessionTokenFetcher.shared.clearSignedOutSessions()
  }
}
