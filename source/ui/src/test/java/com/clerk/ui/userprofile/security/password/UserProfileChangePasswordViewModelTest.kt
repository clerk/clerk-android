package com.clerk.ui.userprofile.security.password

import app.cash.turbine.test
import com.clerk.api.Clerk
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.error.Error
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.user.User
import com.clerk.api.user.updatePassword
import com.clerk.ui.userprofile.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.unmockkAll
import io.mockk.unmockkStatic
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest

@OptIn(ExperimentalCoroutinesApi::class)
class UserProfileChangePasswordViewModelTest {

  @get:org.junit.Rule val dispatcherRule = MainDispatcherRule()

  @BeforeTest
  fun setUp() {
    mockkObject(Clerk)
    every { Clerk.user } returns null
    mockkStatic("com.clerk.api.user.UserKt")
  }

  @AfterTest
  fun tearDown() {
    unmockkStatic("com.clerk.api.user.UserKt")
    unmockkAll()
  }

  @Test
  fun resetPassword_success_setsSuccessState() = runTest {
    val user = mockk<User>()
    every { Clerk.user } returns user
    coEvery { user.updatePassword(any()) } returns ClerkResult.success(user)

    val viewModel = UserProfileChangePasswordViewModel()
    viewModel.state.test {
      assertEquals(UserProfileChangePasswordViewModel.State.Idle, awaitItem())
      viewModel.resetPassword("old", "new", true)
      assertEquals(UserProfileChangePasswordViewModel.State.Loading, awaitItem())
      assertEquals(UserProfileChangePasswordViewModel.State.Success, awaitItem())
    }
    coVerify(exactly = 1) {
      user.updatePassword(
        User.UpdatePasswordParams(
          currentPassword = "old",
          newPassword = "new",
          signOutOfOtherSessions = true,
        )
      )
    }
  }

  @Test
  fun resetPassword_failure_setsErrorState() = runTest {
    val user = mockk<User>()
    every { Clerk.user } returns user
    val error = ClerkErrorResponse(errors = listOf(Error(longMessage = "fail")))
    coEvery { user.updatePassword(any()) } returns ClerkResult.Failure(error)

    val viewModel = UserProfileChangePasswordViewModel()
    viewModel.state.test {
      assertEquals(UserProfileChangePasswordViewModel.State.Idle, awaitItem())
      viewModel.resetPassword("old", "new", false)
      assertEquals(UserProfileChangePasswordViewModel.State.Loading, awaitItem())
      assertEquals(UserProfileChangePasswordViewModel.State.Error("fail"), awaitItem())
    }
  }

  @Test
  fun resetPassword_withoutUser_setsGuardError() = runTest {
    every { Clerk.user } returns null

    val viewModel = UserProfileChangePasswordViewModel()
    viewModel.state.test {
      assertEquals(UserProfileChangePasswordViewModel.State.Idle, awaitItem())
      viewModel.resetPassword("old", "new", false)
      assertEquals(UserProfileChangePasswordViewModel.State.Loading, awaitItem())
      assertEquals(
        UserProfileChangePasswordViewModel.State.Error("User does not exist"),
        awaitItem(),
      )
    }
  }

  @Test
  fun resetPassword_afterResetState_reportsTheSameFailureAgain() = runTest {
    val user = mockk<User>()
    every { Clerk.user } returns user
    val error = ClerkErrorResponse(errors = listOf(Error(longMessage = "fail")))
    coEvery { user.updatePassword(any()) } returns ClerkResult.Failure(error)

    val viewModel = UserProfileChangePasswordViewModel()
    viewModel.state.test {
      assertEquals(UserProfileChangePasswordViewModel.State.Idle, awaitItem())
      viewModel.resetPassword("old", "new", false)
      assertEquals(UserProfileChangePasswordViewModel.State.Loading, awaitItem())
      assertEquals(UserProfileChangePasswordViewModel.State.Error("fail"), awaitItem())
      viewModel.resetState()
      assertEquals(UserProfileChangePasswordViewModel.State.Idle, awaitItem())
      viewModel.resetPassword("old", "new", false)
      assertEquals(UserProfileChangePasswordViewModel.State.Loading, awaitItem())
      assertEquals(UserProfileChangePasswordViewModel.State.Error("fail"), awaitItem())
    }
  }

  @Test
  fun clearError_keepsALaterLoadingState() = runTest {
    val user = mockk<User>()
    every { Clerk.user } returns user
    coEvery { user.updatePassword(any()) } coAnswers { awaitCancellation() }

    val viewModel = UserProfileChangePasswordViewModel()
    every { Clerk.user } returns null
    viewModel.resetPassword("old", "new", false)
    assertEquals(
      UserProfileChangePasswordViewModel.State.Error("User does not exist"),
      viewModel.state.value,
    )

    every { Clerk.user } returns user
    viewModel.resetPassword("old", "new", false)
    viewModel.clearError("User does not exist")

    assertEquals(UserProfileChangePasswordViewModel.State.Loading, viewModel.state.value)
  }

  @Test
  fun resetState_afterError_setsIdle() = runTest {
    every { Clerk.user } returns null

    val viewModel = UserProfileChangePasswordViewModel()
    viewModel.state.test {
      assertEquals(UserProfileChangePasswordViewModel.State.Idle, awaitItem())
      viewModel.resetPassword("old", "new", false)
      assertEquals(UserProfileChangePasswordViewModel.State.Loading, awaitItem())
      assertEquals(
        UserProfileChangePasswordViewModel.State.Error("User does not exist"),
        awaitItem(),
      )
      viewModel.resetState()
      assertEquals(UserProfileChangePasswordViewModel.State.Idle, awaitItem())
      advanceUntilIdle()
      expectNoEvents()
    }
  }
}
