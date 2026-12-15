package com.clerk.api.session

import com.clerk.api.Clerk
import com.clerk.api.ClerkStateResetRule
import com.clerk.api.network.ClerkApi
import com.clerk.api.network.api.SessionApi
import com.clerk.api.network.model.client.Client
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.token.TokenResource
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.restorecredentials.RestoreCredentials
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.runs
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SessionDeleteTest {
  @get:Rule val clerkState = ClerkStateResetRule()
  private lateinit var sessionApi: SessionApi

  @Before
  fun setup() {
    sessionApi = mockk()
    mockkObject(ClerkApi)
    every { ClerkApi.session } returns sessionApi
    mockkObject(RestoreCredentials)
    coEvery { RestoreCredentials.clearSilentlyAfterSessionSignOut(any()) } just runs
  }

  @Test
  fun `delete removes only the target session`() = runTest {
    val session = session("sess_target")
    val result = ClerkResult.success(session)
    coEvery { sessionApi.removeSession("sess_target") } returns result

    assertSame(result, session.delete())
    coVerify(exactly = 1) { sessionApi.removeSession("sess_target") }
    coVerify(exactly = 0) { sessionApi.deleteSessions(any()) }
  }

  @Test
  fun `delete drops the session from the client and refuses it tokens`() = runTest {
    val active = session("sess_active")
    val target = session("sess_target")
    Clerk.updateClient(twoSessionClient(active, target))
    coEvery { sessionApi.removeSession("sess_target") } returns ClerkResult.success(target)

    target.delete()

    assertEquals(listOf(active), Clerk.client.sessions)
    assertEquals(active, Clerk.session)
    assertEquals(
      SessionTokenFetcher.TOKEN_REQUEST_SUPERSEDED_ERROR_CODE,
      tokenFailureCode(SessionTokenFetcher.shared.getTokenResult(target)),
    )
    coVerify(exactly = 1) { RestoreCredentials.clearSilentlyAfterSessionSignOut(null) }
  }

  @Test
  fun `delete refuses tokens before the response client stops listing the session`() = runTest {
    val active = session("sess_active")
    val target = session("sess_target")
    Clerk.updateClient(twoSessionClient(active, target))
    var tokenAfterPiggybackedClient: ClerkResult<TokenResource, ClerkErrorResponse>? = null
    coEvery { sessionApi.removeSession("sess_target") } coAnswers
      {
        Clerk.applyClientResponse(
          Client(id = "client_123", sessions = listOf(active), lastActiveSessionId = active.id),
          order = null,
        )
        tokenAfterPiggybackedClient = SessionTokenFetcher.shared.getTokenResult(target)
        ClerkResult.success(target)
      }

    target.delete()

    assertEquals(
      SessionTokenFetcher.TOKEN_REQUEST_SUPERSEDED_ERROR_CODE,
      tokenFailureCode(tokenAfterPiggybackedClient),
    )
  }

  @Test
  fun `delete keeps the session when the request fails`() = runTest {
    val active = session("sess_active")
    val target = session("sess_target")
    Clerk.updateClient(twoSessionClient(active, target))
    val failure =
      ClerkResult.httpFailure(code = 500, error = ClerkErrorResponse(errors = emptyList()))
    coEvery { sessionApi.removeSession("sess_target") } returns failure

    assertSame(failure, target.delete())

    assertEquals(listOf(active, target), Clerk.client.sessions)
    coVerify(exactly = 0) { RestoreCredentials.clearSilentlyAfterSessionSignOut(any()) }
  }

  private fun tokenFailureCode(result: ClerkResult<TokenResource, ClerkErrorResponse>?): String? =
    (result as ClerkResult.Failure).error?.errors?.single()?.code

  private fun twoSessionClient(active: Session, other: Session): Client =
    Client(id = "client_123", sessions = listOf(active, other), lastActiveSessionId = active.id)

  private fun session(id: String): Session =
    Session(
      id = id,
      status = Session.SessionStatus.ACTIVE,
      expireAt = 10_000L,
      lastActiveAt = 1_000L,
      createdAt = 1_000L,
      updatedAt = 1_000L,
    )
}
