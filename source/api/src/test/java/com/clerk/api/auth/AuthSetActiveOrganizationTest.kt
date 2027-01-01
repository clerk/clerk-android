package com.clerk.api.auth

import com.clerk.api.Clerk
import com.clerk.api.network.ClerkApi
import com.clerk.api.network.api.ClientApi
import com.clerk.api.network.api.SET_ACTIVE_INTENT_SELECT_ORG
import com.clerk.api.network.api.SET_ACTIVE_INTENT_SELECT_SESSION
import com.clerk.api.network.model.client.Client
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.session.Session
import com.clerk.api.session.SessionTokenFetcher
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class AuthSetActiveOrganizationTest {

  @Before
  fun setup() {
    Clerk.updateClient(Client())
  }

  @After
  fun tearDown() {
    unmockkAll()
    Clerk.updateClient(Client())
    SessionTokenFetcher.shared.reset()
    SessionTokenFetcher.shared.clearSignedOutSessions()
    Clerk.stateStore.reset()
  }

  @Test
  fun `setActive without an organization keeps the target session's organization when switching sessions`() =
    runTest {
      val firstSession = testSession("sess_1", lastActiveOrganizationId = "org_1")
      val secondSession = testSession("sess_2", lastActiveOrganizationId = "org_2")
      val clientApi = mockk<ClientApi>()
      mockkObject(ClerkApi)
      every { ClerkApi.client } returns clientApi
      coEvery {
        clientApi.setActive(secondSession.id, "org_2", SET_ACTIVE_INTENT_SELECT_SESSION)
      } returns ClerkResult.success(secondSession.copy(lastActiveOrganizationId = null))
      coEvery { clientApi.get(any()) } returns
        ClerkResult.apiFailure(ClerkErrorResponse(errors = emptyList()))
      Clerk.updateClient(
        Client(
          id = "client_123",
          sessions = listOf(firstSession, secondSession),
          lastActiveSessionId = firstSession.id,
        )
      )

      val result = Auth().setActive(sessionId = secondSession.id)

      assertTrue(result is ClerkResult.Success)
      assertEquals(secondSession.id, Clerk.client.lastActiveSessionId)
      assertEquals("org_2", Clerk.sessionFlow.value?.lastActiveOrganizationId)
      coVerify(exactly = 1) {
        clientApi.setActive(secondSession.id, "org_2", SET_ACTIVE_INTENT_SELECT_SESSION)
      }
    }

  @Test
  fun `setActive without an organization selects the personal account on the current session`() =
    runTest {
      val currentSession = testSession("sess_1", lastActiveOrganizationId = "org_1")
      val clientApi = mockk<ClientApi>()
      mockkObject(ClerkApi)
      every { ClerkApi.client } returns clientApi
      coEvery { clientApi.setActive(currentSession.id, "", SET_ACTIVE_INTENT_SELECT_ORG) } returns
        ClerkResult.success(currentSession.copy(lastActiveOrganizationId = null))
      coEvery { clientApi.get(any()) } returns
        ClerkResult.apiFailure(ClerkErrorResponse(errors = emptyList()))
      Clerk.updateClient(
        Client(
          id = "client_123",
          sessions = listOf(currentSession),
          lastActiveSessionId = currentSession.id,
        )
      )

      val result = Auth().setActive(sessionId = currentSession.id)

      assertTrue(result is ClerkResult.Success)
      assertNull(Clerk.sessionFlow.value?.lastActiveOrganizationId)
      coVerify(exactly = 1) {
        clientApi.setActive(currentSession.id, "", SET_ACTIVE_INTENT_SELECT_ORG)
      }
    }

  private fun testSession(id: String, lastActiveOrganizationId: String? = null): Session =
    Session(
      id = id,
      status = Session.SessionStatus.ACTIVE,
      expireAt = 10_000,
      lastActiveAt = 1_000,
      lastActiveOrganizationId = lastActiveOrganizationId,
      createdAt = 1_000,
      updatedAt = 1_000,
    )
}
