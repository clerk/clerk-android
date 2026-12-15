package com.clerk.ui.organizationprofile.members

import com.clerk.api.network.ClerkPaginatedResponse
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.error.Error
import com.clerk.api.network.model.userdata.PublicUserData
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.organizations.Organization
import com.clerk.api.organizations.OrganizationInvitation
import com.clerk.api.organizations.OrganizationMembership
import com.clerk.api.organizations.OrganizationMembershipRequest
import com.clerk.api.organizations.OrganizationSystemPermission
import com.clerk.api.organizations.Role
import com.clerk.api.organizations.accept
import com.clerk.api.organizations.getInvitations
import com.clerk.api.organizations.getMembershipRequests
import com.clerk.api.organizations.getOrganizationMemberships
import com.clerk.api.organizations.getRolesPaginated
import com.clerk.api.organizations.removeMember
import com.clerk.api.organizations.updateMembership
import com.clerk.ui.userprofile.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.unmockkStatic
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonNull

@OptIn(ExperimentalCoroutinesApi::class)
class OrganizationMembersViewModelTest {

  private val dispatcher = StandardTestDispatcher()
  @get:org.junit.Rule val dispatcherRule = MainDispatcherRule(dispatcher)

  @BeforeTest
  fun setUp() {
    mockkStatic("com.clerk.api.organizations.OrganizationKt")
    mockkStatic("com.clerk.api.organizations.OrganizationMembershipKt")
    mockkStatic("com.clerk.api.organizations.OrganizationMembershipRequestKt")
  }

  @AfterTest
  fun tearDown() {
    unmockkStatic("com.clerk.api.organizations.OrganizationKt")
    unmockkStatic("com.clerk.api.organizations.OrganizationMembershipKt")
    unmockkStatic("com.clerk.api.organizations.OrganizationMembershipRequestKt")
    unmockkAll()
  }

  @Test
  fun `load populates visible resources and role migration flag`() = runTest {
    val organization = organization()
    val viewer = viewerMembership()
    val member = member("mem_1", "Ada", "Lovelace")
    val invitation = invitation("inv_1")
    val request = request("req_1")
    val roles = listOf(role("org:admin", "Admin"), role("org:member", "Member"))
    coEvery { organization.getRolesPaginated() } returns
      ClerkResult.success(
        ClerkPaginatedResponse(data = roles, totalCount = 2, hasRoleSetMigration = true)
      )
    coEvery { organization.getOrganizationMemberships(query = null, limit = 2, offset = 0) } returns
      ClerkResult.success(
        ClerkPaginatedResponse(data = listOf(member), totalCount = 1, hasRoleSetMigration = true)
      )
    coEvery {
      organization.getInvitations(
        limit = 2,
        offset = 0,
        status = OrganizationInvitation.Status.Pending,
      )
    } returns ClerkResult.success(ClerkPaginatedResponse(data = listOf(invitation), totalCount = 1))
    coEvery {
      organization.getMembershipRequests(limit = 2, offset = 0, status = "pending")
    } returns ClerkResult.success(ClerkPaginatedResponse(data = listOf(request), totalCount = 1))

    val viewModel = viewModel(pageSize = 2)
    viewModel.load(organization = organization, membership = viewer, domainsEnabled = true)
    advanceUntilIdle()

    val state = viewModel.state.value
    assertEquals(
      listOf(
        OrganizationMembersTab.Members,
        OrganizationMembersTab.Invitations,
        OrganizationMembersTab.Requests,
      ),
      state.availableTabs,
    )
    assertEquals(OrganizationMembersTab.Members, state.selectedTab)
    assertEquals(listOf(member), state.members)
    assertEquals(listOf(invitation), state.invitations)
    assertEquals(listOf(request), state.requests)
    assertTrue(state.hasRoleSetMigration)
    assertFalse(state.isLoadingInitial)
    assertNull(state.errorMessage)
  }

  @Test
  fun `load selects requested initial tab when available`() = runTest {
    val organization = organization()
    val viewer = viewerMembership()
    stubManageResources(organization)
    coEvery { organization.getOrganizationMemberships(query = null, limit = 2, offset = 0) } returns
      ClerkResult.success(ClerkPaginatedResponse(data = emptyList(), totalCount = 0))

    val viewModel = viewModel(pageSize = 2)
    viewModel.load(
      organization = organization,
      membership = viewer,
      domainsEnabled = true,
      initialTab = OrganizationMembersTab.Invitations,
    )
    advanceUntilIdle()

    assertEquals(OrganizationMembersTab.Invitations, viewModel.state.value.selectedTab)
  }

  @Test
  fun `loadMoreMembers appends next page`() = runTest {
    val organization = organization()
    val viewer = viewerMembership()
    val first = member("mem_1", "Ada", "Lovelace")
    val second = member("mem_2", "Grace", "Hopper")
    stubManageResources(organization)
    coEvery { organization.getOrganizationMemberships(query = null, limit = 1, offset = 0) } returns
      ClerkResult.success(ClerkPaginatedResponse(data = listOf(first), totalCount = 2))
    coEvery { organization.getOrganizationMemberships(query = null, limit = 1, offset = 1) } returns
      ClerkResult.success(ClerkPaginatedResponse(data = listOf(second), totalCount = 2))

    val viewModel = viewModel(pageSize = 1)
    viewModel.load(organization = organization, membership = viewer, domainsEnabled = true)
    advanceUntilIdle()
    viewModel.loadMoreMembers()
    advanceUntilIdle()

    val state = viewModel.state.value
    assertEquals(listOf(first, second), state.members)
    assertFalse(state.membersHasNextPage)
  }

  @Test
  fun `member search is debounced and skips duplicate rapid requests`() = runTest {
    val organization = organization()
    val viewer =
      viewerMembership(permissions = listOf(OrganizationSystemPermission.READ_MEMBERSHIPS))
    coEvery { organization.getOrganizationMemberships(query = null, limit = 2, offset = 0) } returns
      ClerkResult.success(ClerkPaginatedResponse(data = emptyList(), totalCount = 0))
    coEvery {
      organization.getOrganizationMemberships(query = "ada", limit = 2, offset = 0)
    } returns
      ClerkResult.success(
        ClerkPaginatedResponse(data = listOf(member("mem_1", "Ada")), totalCount = 1)
      )

    val viewModel = viewModel(pageSize = 2)
    viewModel.load(organization = organization, membership = viewer, domainsEnabled = false)
    advanceUntilIdle()

    viewModel.setMemberQuery("a")
    viewModel.setMemberQuery("ad")
    viewModel.setMemberQuery("ada")
    assertTrue(viewModel.state.value.isSearchingMembers)
    advanceTimeBy(299)
    coVerify(exactly = 0) {
      organization.getOrganizationMemberships(query = "ada", limit = 2, offset = 0)
    }
    advanceTimeBy(1)
    advanceUntilIdle()

    coVerify(exactly = 1) {
      organization.getOrganizationMemberships(query = "ada", limit = 2, offset = 0)
    }
    assertEquals("ada", viewModel.state.value.memberQuery)
    assertEquals("Ada", viewModel.state.value.members.first().publicUserData?.firstName)
    assertFalse(viewModel.state.value.isSearchingMembers)
  }

  @Test
  fun `submitMemberSearch runs current query immediately and cancels debounce`() = runTest {
    val organization = organization()
    val viewer =
      viewerMembership(permissions = listOf(OrganizationSystemPermission.READ_MEMBERSHIPS))
    coEvery { organization.getOrganizationMemberships(query = null, limit = 2, offset = 0) } returns
      ClerkResult.success(ClerkPaginatedResponse(data = emptyList(), totalCount = 0))
    coEvery {
      organization.getOrganizationMemberships(query = "ada", limit = 2, offset = 0)
    } returns
      ClerkResult.success(
        ClerkPaginatedResponse(data = listOf(member("mem_1", "Ada")), totalCount = 1)
      )

    val viewModel = viewModel(pageSize = 2)
    viewModel.load(organization = organization, membership = viewer, domainsEnabled = false)
    advanceUntilIdle()

    viewModel.setMemberQuery("ada")
    viewModel.submitMemberSearch()
    assertTrue(viewModel.state.value.isSearchingMembers)
    advanceUntilIdle()
    advanceTimeBy(300)
    advanceUntilIdle()

    coVerify(exactly = 1) {
      organization.getOrganizationMemberships(query = "ada", limit = 2, offset = 0)
    }
    assertEquals("Ada", viewModel.state.value.members.first().publicUserData?.firstName)
    assertFalse(viewModel.state.value.isSearchingMembers)
  }

  @Test
  fun `role migration disables member role update`() = runTest {
    val organization = organization()
    val viewer = viewerMembership()
    val member = member("mem_1", "Ada")
    stubManageResources(organization)
    coEvery { organization.getOrganizationMemberships(query = null, limit = 2, offset = 0) } returns
      ClerkResult.success(
        ClerkPaginatedResponse(data = listOf(member), totalCount = 1, hasRoleSetMigration = true)
      )

    val viewModel = viewModel(pageSize = 2)
    viewModel.load(organization = organization, membership = viewer, domainsEnabled = true)
    advanceUntilIdle()
    viewModel.updateMemberRole(member, "org:admin")
    advanceUntilIdle()

    coVerify(exactly = 0) { member.updateMembership(userId = "user_mem_1", role = "org:admin") }
    assertEquals(listOf(member), viewModel.state.value.members)
  }

  @Test
  fun `removeMember exposes active mutation and removes the member`() = runTest {
    val organization = organization()
    val viewer = viewerMembership()
    val member = member("mem_1", "Ada")
    stubManageResources(organization)
    coEvery { organization.getOrganizationMemberships(query = null, limit = 2, offset = 0) } returns
      ClerkResult.success(ClerkPaginatedResponse(data = listOf(member), totalCount = 1))
    coEvery { organization.removeMember(userId = "user_mem_1") } returns ClerkResult.success(member)

    val viewModel = viewModel(pageSize = 2)
    viewModel.load(organization = organization, membership = viewer, domainsEnabled = true)
    advanceUntilIdle()
    viewModel.removeMember(member)

    assertEquals(member.id, viewModel.state.value.activeMutationId)
    advanceUntilIdle()
    assertEquals(emptyList(), viewModel.state.value.members)
    assertEquals(0, viewModel.state.value.membersTotalCount)
    assertNull(viewModel.state.value.activeMutationId)
  }

  @Test
  fun `acceptRequest removes request from state`() = runTest {
    val organization = organization()
    val viewer = viewerMembership()
    val request = request("req_1")
    stubManageResources(organization)
    coEvery { organization.getOrganizationMemberships(query = null, limit = 2, offset = 0) } returns
      ClerkResult.success(ClerkPaginatedResponse(data = emptyList(), totalCount = 0))
    coEvery {
      organization.getMembershipRequests(limit = 2, offset = 0, status = "pending")
    } returns ClerkResult.success(ClerkPaginatedResponse(data = listOf(request), totalCount = 1))
    coEvery { request.accept() } returns ClerkResult.success(request.copy(status = "accepted"))

    val viewModel = viewModel(pageSize = 2)
    viewModel.load(organization = organization, membership = viewer, domainsEnabled = true)
    advanceUntilIdle()
    viewModel.acceptRequest(request)
    advanceUntilIdle()

    assertEquals(emptyList(), viewModel.state.value.requests)
    assertEquals(0, viewModel.state.value.requestsTotalCount)
  }

  @Test
  fun `load failure stores error message`() = runTest {
    val organization = organization()
    val viewer =
      viewerMembership(permissions = listOf(OrganizationSystemPermission.READ_MEMBERSHIPS))
    coEvery { organization.getOrganizationMemberships(query = null, limit = 2, offset = 0) } returns
      ClerkResult.Failure(ClerkErrorResponse(errors = listOf(Error(longMessage = "boom"))))

    val viewModel = viewModel(pageSize = 2)
    viewModel.load(organization = organization, membership = viewer, domainsEnabled = false)
    advanceUntilIdle()

    assertEquals("boom", viewModel.state.value.errorMessage)
    assertFalse(viewModel.state.value.isLoadingInitial)
  }

  @Test
  fun `load with the same organization and membership keeps loaded pages without refetching`() =
    runTest {
      val organization = organization()
      val viewer = viewerMembership()
      val first = member("mem_1", "Ada")
      val second = member("mem_2", "Grace")
      stubManageResources(organization)
      coEvery {
        organization.getOrganizationMemberships(query = null, limit = 1, offset = 0)
      } returns ClerkResult.success(ClerkPaginatedResponse(data = listOf(first), totalCount = 2))
      coEvery {
        organization.getOrganizationMemberships(query = null, limit = 1, offset = 1)
      } returns ClerkResult.success(ClerkPaginatedResponse(data = listOf(second), totalCount = 2))

      val viewModel = viewModel(pageSize = 1)
      viewModel.load(organization = organization, membership = viewer, domainsEnabled = true)
      advanceUntilIdle()
      viewModel.loadMoreMembers()
      advanceUntilIdle()

      viewModel.load(organization = organization, membership = viewer, domainsEnabled = true)
      assertFalse(viewModel.state.value.isLoadingInitial)
      advanceUntilIdle()

      assertEquals(listOf(first, second), viewModel.state.value.members)
      coVerify(exactly = 1) {
        organization.getOrganizationMemberships(query = null, limit = 1, offset = 0)
      }
    }

  @Test
  fun `load with a different organization reloads members`() = runTest {
    val acme = organization(id = "org_acme")
    val globex = organization(id = "org_globex")
    val viewer = viewerMembership()
    val ada = member("mem_1", "Ada")
    val grace = member("mem_2", "Grace")
    stubManageResources(acme)
    stubManageResources(globex)
    coEvery { acme.getOrganizationMemberships(query = null, limit = 2, offset = 0) } returns
      ClerkResult.success(ClerkPaginatedResponse(data = listOf(ada), totalCount = 1))
    coEvery { globex.getOrganizationMemberships(query = null, limit = 2, offset = 0) } returns
      ClerkResult.success(ClerkPaginatedResponse(data = listOf(grace), totalCount = 1))

    val viewModel = viewModel(pageSize = 2)
    viewModel.load(organization = acme, membership = viewer, domainsEnabled = true)
    advanceUntilIdle()
    viewModel.load(organization = globex, membership = viewer, domainsEnabled = true)
    advanceUntilIdle()

    assertEquals(listOf(grace), viewModel.state.value.members)
    coVerify(exactly = 1) {
      globex.getOrganizationMemberships(query = null, limit = 2, offset = 0)
    }
  }

  @Test
  fun `a new refresh key or a retry reloads members`() = runTest {
    val organization = organization()
    val viewer =
      viewerMembership(permissions = listOf(OrganizationSystemPermission.READ_MEMBERSHIPS))
    coEvery { organization.getOrganizationMemberships(query = null, limit = 2, offset = 0) } returns
      ClerkResult.success(ClerkPaginatedResponse(data = emptyList(), totalCount = 0))

    val viewModel = viewModel(pageSize = 2)
    viewModel.load(organization = organization, membership = viewer, domainsEnabled = false)
    advanceUntilIdle()
    viewModel.load(
      organization = organization,
      membership = viewer,
      domainsEnabled = false,
      refreshKey = 1,
    )
    advanceUntilIdle()
    viewModel.retry()
    advanceUntilIdle()

    coVerify(exactly = 3) {
      organization.getOrganizationMemberships(query = null, limit = 2, offset = 0)
    }
  }

  @Test
  fun `a members page from before a search finishing after it is not appended`() = runTest {
    val organization = organization()
    val viewer =
      viewerMembership(permissions = listOf(OrganizationSystemPermission.READ_MEMBERSHIPS))
    val ada = member("mem_1", "Ada")
    val grace = member("mem_2", "Grace")
    val olderPage = CompletableDeferred<MembersPageResult>()
    coEvery { organization.getOrganizationMemberships(query = null, limit = 1, offset = 0) } returns
      ClerkResult.success(ClerkPaginatedResponse(data = listOf(ada), totalCount = 2))
    coEvery {
      organization.getOrganizationMemberships(query = null, limit = 1, offset = 1)
    } coAnswers
      {
        olderPage.await()
      }
    coEvery {
      organization.getOrganizationMemberships(query = "grace", limit = 1, offset = 0)
    } returns ClerkResult.success(ClerkPaginatedResponse(data = listOf(grace), totalCount = 1))

    val viewModel = viewModel(pageSize = 1)
    viewModel.load(organization = organization, membership = viewer, domainsEnabled = false)
    advanceUntilIdle()
    viewModel.loadMoreMembers()
    advanceUntilIdle()
    viewModel.setMemberQuery("grace")
    advanceUntilIdle()
    olderPage.complete(
      ClerkResult.success(
        ClerkPaginatedResponse(data = listOf(member("mem_3", "Bob")), totalCount = 2)
      )
    )
    advanceUntilIdle()

    val state = viewModel.state.value
    assertEquals(listOf(grace), state.members)
    assertFalse(state.membersHasNextPage)
    assertFalse(state.isLoadingMoreMembers)
  }

  @Test
  fun `a members page from an older list finishing after a reload is not appended`() = runTest {
    val organization = organization()
    val viewer =
      viewerMembership(permissions = listOf(OrganizationSystemPermission.READ_MEMBERSHIPS))
    val ada = member("mem_1", "Ada")
    val bob = member("mem_3", "Bob")
    val olderPage = CompletableDeferred<MembersPageResult>()
    coEvery { organization.getOrganizationMemberships(query = null, limit = 1, offset = 0) } returns
      ClerkResult.success(ClerkPaginatedResponse(data = listOf(ada), totalCount = 2))
    coEvery {
      organization.getOrganizationMemberships(query = null, limit = 1, offset = 1)
    } coAnswers
      {
        olderPage.await()
      }

    val viewModel = viewModel(pageSize = 1)
    viewModel.load(organization = organization, membership = viewer, domainsEnabled = false)
    advanceUntilIdle()
    viewModel.loadMoreMembers()
    advanceUntilIdle()
    viewModel.load(
      organization = organization,
      membership = viewer,
      domainsEnabled = false,
      refreshKey = 1,
    )
    advanceUntilIdle()
    olderPage.complete(
      ClerkResult.success(ClerkPaginatedResponse(data = listOf(bob), totalCount = 2))
    )
    advanceUntilIdle()

    assertEquals(listOf(ada), viewModel.state.value.members)
    assertFalse(viewModel.state.value.isLoadingMoreMembers)
    assertTrue(viewModel.state.value.membersHasNextPage)

    viewModel.loadMoreMembers()
    advanceUntilIdle()

    assertEquals(listOf(ada, bob), viewModel.state.value.members)
  }

  @Test
  fun `an invitations page from an older list finishing after a reload is not appended`() =
    runTest {
      val organization = organization()
      val viewer = viewerMembership()
      val first = invitation("inv_1")
      val olderPage =
        CompletableDeferred<
          ClerkResult<ClerkPaginatedResponse<OrganizationInvitation>, ClerkErrorResponse>
        >()
      stubManageResources(organization)
      coEvery {
        organization.getOrganizationMemberships(query = null, limit = 1, offset = 0)
      } returns ClerkResult.success(ClerkPaginatedResponse(data = emptyList(), totalCount = 0))
      coEvery {
        organization.getInvitations(
          limit = 1,
          offset = 0,
          status = OrganizationInvitation.Status.Pending,
        )
      } returns ClerkResult.success(ClerkPaginatedResponse(data = listOf(first), totalCount = 2))
      coEvery {
        organization.getInvitations(
          limit = 1,
          offset = 1,
          status = OrganizationInvitation.Status.Pending,
        )
      } coAnswers
        {
          olderPage.await()
        }

      val viewModel = viewModel(pageSize = 1)
      viewModel.load(organization = organization, membership = viewer, domainsEnabled = true)
      advanceUntilIdle()
      viewModel.loadMoreInvitations()
      advanceUntilIdle()
      viewModel.retry()
      advanceUntilIdle()
      olderPage.complete(
        ClerkResult.success(
          ClerkPaginatedResponse(data = listOf(invitation("inv_2")), totalCount = 2)
        )
      )
      advanceUntilIdle()

      assertEquals(listOf(first), viewModel.state.value.invitations)
      assertFalse(viewModel.state.value.isLoadingMoreInvitations)
      assertTrue(viewModel.state.value.invitationsHasNextPage)
    }

  private fun viewModel(pageSize: Int): OrganizationMembersViewModel {
    return OrganizationMembersViewModel(pageSize = pageSize, dispatcher = dispatcher)
  }

  private fun stubManageResources(organization: Organization) {
    coEvery { organization.getRolesPaginated() } returns
      ClerkResult.success(
        ClerkPaginatedResponse(
          data = listOf(role("org:admin", "Admin"), role("org:member", "Member")),
          totalCount = 2,
        )
      )
    coEvery {
      organization.getInvitations(
        limit = any(),
        offset = any(),
        status = OrganizationInvitation.Status.Pending,
      )
    } returns ClerkResult.success(ClerkPaginatedResponse(data = emptyList(), totalCount = 0))
    coEvery {
      organization.getMembershipRequests(limit = any(), offset = any(), status = "pending")
    } returns ClerkResult.success(ClerkPaginatedResponse(data = emptyList(), totalCount = 0))
  }

  private fun organization(
    id: String = "org_123",
    maxAllowedMemberships: Int = 0,
    membersCount: Int? = null,
    pendingCount: Int? = null,
  ): Organization {
    return Organization(
      id = id,
      name = "Acme",
      slug = "acme",
      imageUrl = "",
      membersCount = membersCount,
      pendingInvitationsCount = pendingCount,
      maxAllowedMemberships = maxAllowedMemberships,
      adminDeleteEnabled = true,
      createdAt = 1,
      updatedAt = 1,
      publicMetadata = JsonNull,
    )
  }

  private fun viewerMembership(
    permissions: List<OrganizationSystemPermission> =
      listOf(
        OrganizationSystemPermission.READ_MEMBERSHIPS,
        OrganizationSystemPermission.MANAGE_MEMBERSHIPS,
      )
  ): OrganizationMembership {
    return member("viewer", "Viewer").copy(permissions = permissions.map { it.value })
  }

  private fun member(
    id: String,
    firstName: String,
    lastName: String? = null,
    role: String = "org:member",
  ): OrganizationMembership {
    return OrganizationMembership(
      id = id,
      publicMetadata = JsonNull,
      role = role,
      roleName = if (role == "org:admin") "Admin" else "Member",
      permissions = emptyList(),
      publicUserData =
        PublicUserData(
          firstName = firstName,
          lastName = lastName,
          imageUrl = "",
          hasImage = false,
          identifier = "${firstName.lowercase()}@example.com",
          userId = "user_$id",
        ),
      organization = organization(),
      createdAt = 1,
      updatedAt = 1,
    )
  }

  private fun invitation(id: String): OrganizationInvitation {
    return OrganizationInvitation(
      id = id,
      emailAddress = "$id@example.com",
      organizationId = "org_123",
      publicMetadata = JsonNull,
      role = "org:member",
      status = OrganizationInvitation.Status.Pending,
      createdAt = 1,
      updatedAt = 1,
    )
  }

  private fun request(id: String): OrganizationMembershipRequest {
    return OrganizationMembershipRequest(
      id = id,
      organizationId = "org_123",
      publicUserData =
        PublicUserData(
          firstName = "Request",
          lastName = id,
          imageUrl = "",
          hasImage = false,
          identifier = "$id@example.com",
          userId = "user_$id",
        ),
      status = "pending",
      createdAt = 1,
      updatedAt = 1,
    )
  }

  private fun role(key: String, name: String): Role {
    return Role(
      id = key,
      key = key,
      name = name,
      description = name,
      permissions = emptyList(),
      createdAt = 1,
      updatedAt = 1,
    )
  }
}

private typealias MembersPageResult =
  ClerkResult<ClerkPaginatedResponse<OrganizationMembership>, ClerkErrorResponse>
