package com.clerk.ui.userprofile.security.passkey.rename

import app.cash.turbine.test
import com.clerk.api.Clerk
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.error.Error
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.passkeys.Passkey
import com.clerk.api.passkeys.update
import com.clerk.api.user.User
import com.clerk.ui.userprofile.MainDispatcherRule
import io.mockk.coEvery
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
class UserProfilePasskeyRenameViewModelTest {

  @get:org.junit.Rule val dispatcherRule = MainDispatcherRule()

  @BeforeTest
  fun setUp() {
    mockkObject(Clerk)
    mockkStatic("com.clerk.api.passkeys.PasskeyKt")
  }

  @AfterTest
  fun tearDown() {
    unmockkStatic("com.clerk.api.passkeys.PasskeyKt")
    unmockkAll()
  }

  @Test
  fun `successful rename state can be reset before reopening`() = runTest {
    val passkey = mockk<Passkey>()
    val user = mockk<User>()
    every { passkey.id } returns "passkey_123"
    every { user.passkeys } returns listOf(passkey)
    every { Clerk.user } returns user
    coEvery { passkey.update(name = "Work laptop") } returns ClerkResult.success(passkey)

    val viewModel = UserProfilePasskeyRenameViewModel()
    viewModel.state.test {
      assertEquals(UserProfilePasskeyRenameViewModel.State.Idle, awaitItem())

      viewModel.renamePasskey(passkeyId = "passkey_123", newName = "Work laptop")
      assertEquals(UserProfilePasskeyRenameViewModel.State.Loading, awaitItem())
      assertEquals(UserProfilePasskeyRenameViewModel.State.Success, awaitItem())

      viewModel.resetState()
      assertEquals(UserProfilePasskeyRenameViewModel.State.Idle, awaitItem())
    }
  }

  @Test
  fun `rename failure enters Loading first and reports the error`() = runTest {
    val passkey = mockk<Passkey>()
    val user = mockk<User>()
    every { passkey.id } returns "passkey_123"
    every { user.passkeys } returns listOf(passkey)
    every { Clerk.user } returns user
    val error = ClerkErrorResponse(errors = listOf(Error(longMessage = "fail")))
    coEvery { passkey.update(name = "Work laptop") } returns ClerkResult.Failure(error)

    val viewModel = UserProfilePasskeyRenameViewModel()
    viewModel.state.test {
      assertEquals(UserProfilePasskeyRenameViewModel.State.Idle, awaitItem())

      viewModel.renamePasskey(passkeyId = "passkey_123", newName = "Work laptop")
      assertEquals(UserProfilePasskeyRenameViewModel.State.Loading, awaitItem())
      assertEquals(
        UserProfilePasskeyRenameViewModel.State.Error("Failed to rename passkey: fail"),
        awaitItem(),
      )
    }
  }

  @Test
  fun `clearing a shown error does not overwrite a rename that started afterwards`() = runTest {
    val passkey = mockk<Passkey>()
    val user = mockk<User>()
    every { passkey.id } returns "passkey_123"
    every { user.passkeys } returns listOf(passkey)
    every { Clerk.user } returns user
    coEvery { passkey.update(name = "Work laptop") } coAnswers { awaitCancellation() }

    val viewModel = UserProfilePasskeyRenameViewModel()
    viewModel.renamePasskey(passkeyId = "missing", newName = "Work laptop")
    assertEquals(
      UserProfilePasskeyRenameViewModel.State.PasskeyNotFound,
      viewModel.state.value,
    )

    viewModel.renamePasskey(passkeyId = "passkey_123", newName = "Work laptop")
    viewModel.clearError(UserProfilePasskeyRenameViewModel.State.PasskeyNotFound)

    assertEquals(UserProfilePasskeyRenameViewModel.State.Loading, viewModel.state.value)
  }

  @Test
  fun `clearing a shown error keeps a different error that replaced it`() = runTest {
    val passkey = mockk<Passkey>()
    val user = mockk<User>()
    every { passkey.id } returns "passkey_123"
    every { user.passkeys } returns listOf(passkey)
    every { Clerk.user } returns user
    val error = ClerkErrorResponse(errors = listOf(Error(longMessage = "fail")))
    coEvery { passkey.update(name = "Work laptop") } returns ClerkResult.Failure(error)

    val viewModel = UserProfilePasskeyRenameViewModel()
    viewModel.renamePasskey(passkeyId = "missing", newName = "Work laptop")
    viewModel.renamePasskey(passkeyId = "passkey_123", newName = "Work laptop")
    advanceUntilIdle()
    viewModel.clearError(UserProfilePasskeyRenameViewModel.State.PasskeyNotFound)

    assertEquals(
      UserProfilePasskeyRenameViewModel.State.Error("Failed to rename passkey: fail"),
      viewModel.state.value,
    )
  }

  @Test
  fun `clearing an error returns to Idle`() = runTest {
    val user = mockk<User>()
    every { user.passkeys } returns emptyList()
    every { Clerk.user } returns user

    val viewModel = UserProfilePasskeyRenameViewModel()
    viewModel.renamePasskey(passkeyId = "missing", newName = "Work laptop")
    viewModel.clearError(UserProfilePasskeyRenameViewModel.State.PasskeyNotFound)

    assertEquals(UserProfilePasskeyRenameViewModel.State.Idle, viewModel.state.value)
  }

  @Test
  fun `renaming an unknown passkey does not stay in Loading`() = runTest {
    val user = mockk<User>()
    every { user.passkeys } returns emptyList()
    every { Clerk.user } returns user

    val viewModel = UserProfilePasskeyRenameViewModel()
    viewModel.state.test {
      assertEquals(UserProfilePasskeyRenameViewModel.State.Idle, awaitItem())

      viewModel.renamePasskey(passkeyId = "passkey_123", newName = "Work laptop")
      assertEquals(UserProfilePasskeyRenameViewModel.State.Loading, awaitItem())
      assertEquals(UserProfilePasskeyRenameViewModel.State.PasskeyNotFound, awaitItem())
    }
  }
}
