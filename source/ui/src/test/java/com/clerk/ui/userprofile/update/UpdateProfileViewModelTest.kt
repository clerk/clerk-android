package com.clerk.ui.userprofile.update

import android.content.ContentResolver
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.viewModelScope
import app.cash.turbine.test
import com.clerk.api.Clerk
import com.clerk.api.network.model.deleted.DeletedObject
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.error.Error
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.session.Session
import com.clerk.api.user.User
import com.clerk.api.user.User.UpdateParams
import com.clerk.api.user.deleteProfileImage
import com.clerk.api.user.get
import com.clerk.api.user.setProfileImage
import com.clerk.api.user.update
import com.clerk.ui.userprofile.MainDispatcherRule
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.mockkStatic
import io.mockk.slot
import io.mockk.unmockkAll
import io.mockk.unmockkStatic
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class UpdateProfileViewModelTest {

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
  fun removeProfileImage_success_updatesState() = runTest {
    val user = mockk<User>()
    every { Clerk.user } returns user
    coEvery { user.deleteProfileImage() } returns ClerkResult.success(mockk<DeletedObject>())
    coEvery { user.get() } returns ClerkResult.success(user)

    val viewModel = UpdateProfileViewModel()
    viewModel.state.test {
      assertEquals(UpdateProfileViewModel.State.Idle, awaitItem())
      viewModel.removeProfileImage()
      assertEquals(UpdateProfileViewModel.State.Loading, awaitItem())
      assertEquals(UpdateProfileViewModel.State.Success, awaitItem())
    }
    coVerify(exactly = 1) { user.deleteProfileImage() }
    coVerify(exactly = 1) { user.get() }
  }

  @Test
  fun removeProfileImage_failure_emitsError() = runTest {
    val user = mockk<User>()
    every { Clerk.user } returns user
    val error = ClerkErrorResponse(errors = listOf(Error(longMessage = "boom")))
    coEvery { user.deleteProfileImage() } returns ClerkResult.Failure(error)

    val viewModel = UpdateProfileViewModel()
    viewModel.state.test {
      assertEquals(UpdateProfileViewModel.State.Idle, awaitItem())
      viewModel.removeProfileImage()
      assertEquals(UpdateProfileViewModel.State.Loading, awaitItem())
      assertEquals(
        UpdateProfileViewModel.State.Error("Failed to delete profile image: boom"),
        awaitItem(),
      )
    }
  }

  @Test
  fun uploadProfileImage_success_emitsSuccess() = runTest {
    val user = mockk<User>()
    every { Clerk.user } returns user
    val imageFile = mockk<File>()
    coEvery { user.setProfileImage(any()) } returns ClerkResult.success(mockk())
    coEvery { user.get() } returns ClerkResult.success(user)

    val viewModel = UpdateProfileViewModel()
    viewModel.state.test {
      assertEquals(UpdateProfileViewModel.State.Idle, awaitItem())
      viewModel.uploadProfileImage(imageFile)
      assertEquals(UpdateProfileViewModel.State.Loading, awaitItem())
      assertEquals(UpdateProfileViewModel.State.Success, awaitItem())
    }
    coVerify(exactly = 1) { user.setProfileImage(imageFile) }
    coVerify(exactly = 1) { user.get() }
  }

  @Test
  fun uploadProfileImage_fromUri_copiesTheStreamUploadsAndDeletesTheCopy() = runTest {
    val user = mockk<User>()
    every { Clerk.user } returns user
    val uploaded = slot<File>()
    var uploadedContent: String? = null
    coEvery { user.setProfileImage(capture(uploaded)) } answers
      {
        uploadedContent = uploaded.captured.readText()
        File(uploaded.captured.parentFile, "compressed_image.png").writeText("compressed")
        ClerkResult.success(mockk())
      }
    coEvery { user.get() } returns ClerkResult.success(user)
    val uri = mockk<Uri>()
    val contentResolver = mockk<ContentResolver>()
    every { contentResolver.openInputStream(uri) } returns "picture".byteInputStream()
    val cacheDir = createTempDirectory().toFile()

    val viewModel = UpdateProfileViewModel(ioDispatcher = StandardTestDispatcher(testScheduler))
    viewModel.state.test {
      assertEquals(UpdateProfileViewModel.State.Idle, awaitItem())
      viewModel.uploadProfileImage(contentResolver, cacheDir, uri)
      assertEquals(UpdateProfileViewModel.State.Loading, awaitItem())
      assertEquals(UpdateProfileViewModel.State.Success, awaitItem())
    }
    assertEquals(cacheDir, uploaded.captured.parentFile.parentFile)
    assertEquals("picture", uploadedContent)
    assertEquals(emptyList(), cacheDir.listFiles().orEmpty().toList())
  }

  @Test
  fun uploadProfileImage_fromBitmap_writesThePngOffTheMainThreadUploadsAndDeletesTheCopy() =
    runTest {
      val user = mockk<User>()
      every { Clerk.user } returns user
      val uploaded = slot<File>()
      var uploadedSize = -1L
      coEvery { user.setProfileImage(capture(uploaded)) } coAnswers
        {
          uploadedSize = uploaded.captured.length()
          ClerkResult.success(mockk())
        }
      coEvery { user.get() } returns ClerkResult.success(user)
      val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
      val cacheDir = createTempDirectory().toFile()
      val ioDispatcher = StandardTestDispatcher(testScheduler)

      val viewModel = UpdateProfileViewModel(ioDispatcher = ioDispatcher)
      viewModel.state.test {
        assertEquals(UpdateProfileViewModel.State.Idle, awaitItem())
        viewModel.uploadProfileImage(cacheDir, bitmap)
        assertEquals(UpdateProfileViewModel.State.Loading, awaitItem())
        assertEquals(UpdateProfileViewModel.State.Success, awaitItem())
      }
      assertEquals(cacheDir, uploaded.captured.parentFile.parentFile)
      assertTrue(uploadedSize > 0)
      assertEquals(emptyList(), cacheDir.listFiles().orEmpty().toList())
    }

  @Test
  fun uploadProfileImage_fromBitmap_whenTheCacheDirectoryIsUnavailable_emitsImageUnreadable() =
    runTest {
      val user = mockk<User>()
      every { Clerk.user } returns user
      val bitmap = Bitmap.createBitmap(2, 2, Bitmap.Config.ARGB_8888)
      val cacheDir = File(createTempDirectory().toFile(), "missing")

      val viewModel = UpdateProfileViewModel(ioDispatcher = StandardTestDispatcher(testScheduler))
      viewModel.state.test {
        assertEquals(UpdateProfileViewModel.State.Idle, awaitItem())
        viewModel.uploadProfileImage(cacheDir, bitmap)
        assertEquals(UpdateProfileViewModel.State.Loading, awaitItem())
        assertEquals(UpdateProfileViewModel.State.ImageUnreadable, awaitItem())
      }
      coVerify(exactly = 0) { user.setProfileImage(any()) }
    }

  @Test
  fun uploadProfileImage_fromUri_twice_givesEachPickItsOwnFile() = runTest {
    val user = mockk<User>()
    every { Clerk.user } returns user
    val uploaded = mutableListOf<File>()
    coEvery { user.setProfileImage(capture(uploaded)) } returns ClerkResult.success(mockk())
    coEvery { user.get() } returns ClerkResult.success(user)
    val uri = mockk<Uri>()
    val contentResolver = mockk<ContentResolver>()
    every { contentResolver.openInputStream(uri) } returnsMany
      listOf("first".byteInputStream(), "second".byteInputStream())
    val cacheDir = createTempDirectory().toFile()

    val viewModel = UpdateProfileViewModel(ioDispatcher = StandardTestDispatcher(testScheduler))
    viewModel.uploadProfileImage(contentResolver, cacheDir, uri)
    viewModel.uploadProfileImage(contentResolver, cacheDir, uri)
    advanceUntilIdle()

    assertEquals(2, uploaded.size)
    assertTrue(uploaded[0].path != uploaded[1].path)
  }

  @Test
  fun uploadProfileImage_fromUri_whenTheCopyFails_leavesNoFileBehind() = runTest {
    val user = mockk<User>()
    every { Clerk.user } returns user
    val uri = mockk<Uri>()
    val contentResolver = mockk<ContentResolver>()
    every { contentResolver.openInputStream(uri) } returns
      object : InputStream() {
        override fun read(): Int = throw IOException("provider went away")
      }
    val cacheDir = createTempDirectory().toFile()

    val viewModel = UpdateProfileViewModel(ioDispatcher = StandardTestDispatcher(testScheduler))
    viewModel.state.test {
      assertEquals(UpdateProfileViewModel.State.Idle, awaitItem())
      viewModel.uploadProfileImage(contentResolver, cacheDir, uri)
      assertEquals(UpdateProfileViewModel.State.Loading, awaitItem())
      assertEquals(UpdateProfileViewModel.State.ImageUnreadable, awaitItem())
    }
    assertEquals(emptyList(), cacheDir.listFiles().orEmpty().toList())
    coVerify(exactly = 0) { user.setProfileImage(any()) }
  }

  @Test
  fun uploadProfileImage_fromUri_whenCancelledMidUpload_deletesTheCopy() = runTest {
    val user = mockk<User>()
    every { Clerk.user } returns user
    val uploaded = slot<File>()
    coEvery { user.setProfileImage(capture(uploaded)) } coAnswers { awaitCancellation() }
    val uri = mockk<Uri>()
    val contentResolver = mockk<ContentResolver>()
    every { contentResolver.openInputStream(uri) } returns "picture".byteInputStream()
    val cacheDir = createTempDirectory().toFile()

    val viewModel = UpdateProfileViewModel(ioDispatcher = StandardTestDispatcher(testScheduler))
    viewModel.uploadProfileImage(contentResolver, cacheDir, uri)
    runCurrent()
    assertTrue(uploaded.captured.exists())

    viewModel.viewModelScope.cancel()
    runCurrent()

    assertFalse(uploaded.captured.exists())
  }

  @Test
  fun uploadProfileImage_fromUri_whenTheSessionChangesDuringTheCopy_doesNotUpload() = runTest {
    val user = mockk<User>()
    every { Clerk.user } returns user
    val pickedSession = mockk<Session> { every { id } returns "sess_picked" }
    val otherSession = mockk<Session> { every { id } returns "sess_other" }
    every { Clerk.session } returns pickedSession
    val uri = mockk<Uri>()
    val contentResolver = mockk<ContentResolver>()
    every { contentResolver.openInputStream(uri) } answers
      {
        every { Clerk.session } returns otherSession
        "picture".byteInputStream()
      }
    val cacheDir = createTempDirectory().toFile()

    val viewModel = UpdateProfileViewModel(ioDispatcher = StandardTestDispatcher(testScheduler))
    viewModel.state.test {
      assertEquals(UpdateProfileViewModel.State.Idle, awaitItem())
      viewModel.uploadProfileImage(contentResolver, cacheDir, uri)
      assertEquals(UpdateProfileViewModel.State.Loading, awaitItem())
      assertEquals(UpdateProfileViewModel.State.Idle, awaitItem())
    }
    assertEquals(emptyList(), cacheDir.listFiles().orEmpty().toList())
    coVerify(exactly = 0) { user.setProfileImage(any()) }
  }

  @Test
  fun uploadProfileImage_fromUri_withoutStream_emitsErrorInsteadOfCrashing() = runTest {
    val user = mockk<User>()
    every { Clerk.user } returns user
    val uri = mockk<Uri>()
    val contentResolver = mockk<ContentResolver>()
    every { contentResolver.openInputStream(uri) } returns null

    val viewModel = UpdateProfileViewModel(ioDispatcher = StandardTestDispatcher(testScheduler))
    viewModel.state.test {
      assertEquals(UpdateProfileViewModel.State.Idle, awaitItem())
      viewModel.uploadProfileImage(contentResolver, createTempDirectory().toFile(), uri)
      assertEquals(UpdateProfileViewModel.State.Loading, awaitItem())
      assertEquals(UpdateProfileViewModel.State.ImageUnreadable, awaitItem())
    }
    coVerify(exactly = 0) { user.setProfileImage(any()) }
  }

  @Test
  fun uploadProfileImage_fromUri_whenTheProviderThrows_emitsError() = runTest {
    val user = mockk<User>()
    every { Clerk.user } returns user
    val uri = mockk<Uri>()
    val contentResolver = mockk<ContentResolver>()
    every { contentResolver.openInputStream(uri) } throws FileNotFoundException("gone")

    val viewModel = UpdateProfileViewModel(ioDispatcher = StandardTestDispatcher(testScheduler))
    viewModel.state.test {
      assertEquals(UpdateProfileViewModel.State.Idle, awaitItem())
      viewModel.uploadProfileImage(contentResolver, createTempDirectory().toFile(), uri)
      assertEquals(UpdateProfileViewModel.State.Loading, awaitItem())
      assertEquals(UpdateProfileViewModel.State.ImageUnreadable, awaitItem())
    }
    coVerify(exactly = 0) { user.setProfileImage(any()) }
  }

  @Test
  fun uploadProfileImage_fromUri_whenTheProviderThrowsUnchecked_leavesNoFileBehind() {
    val user = mockk<User>()
    every { Clerk.user } returns user
    val uri = mockk<Uri>()
    val contentResolver = mockk<ContentResolver>()
    every { contentResolver.openInputStream(uri) } throws IllegalStateException("provider failed")
    val cacheDir = createTempDirectory().toFile()

    assertFailsWith<IllegalStateException> {
      runTest {
        val viewModel = UpdateProfileViewModel(ioDispatcher = StandardTestDispatcher(testScheduler))
        viewModel.uploadProfileImage(contentResolver, cacheDir, uri)
        advanceUntilIdle()
      }
    }

    assertEquals(emptyList(), cacheDir.listFiles().orEmpty().toList())
    coVerify(exactly = 0) { user.setProfileImage(any()) }
  }

  @Test
  fun clearError_afterTheUnreadableImageWasShown_returnsToIdle() = runTest {
    val user = mockk<User>()
    every { Clerk.user } returns user
    val uri = mockk<Uri>()
    val contentResolver = mockk<ContentResolver>()
    every { contentResolver.openInputStream(uri) } returns null

    val viewModel = UpdateProfileViewModel(ioDispatcher = StandardTestDispatcher(testScheduler))
    viewModel.uploadProfileImage(contentResolver, createTempDirectory().toFile(), uri)
    advanceUntilIdle()
    assertEquals(UpdateProfileViewModel.State.ImageUnreadable, viewModel.state.value)

    viewModel.clearError(UpdateProfileViewModel.State.Error("stale"))
    assertEquals(UpdateProfileViewModel.State.ImageUnreadable, viewModel.state.value)

    viewModel.clearError(UpdateProfileViewModel.State.ImageUnreadable)
    assertEquals(UpdateProfileViewModel.State.Idle, viewModel.state.value)
  }

  @Test
  fun save_success_setsSuccessState() = runTest {
    val user = mockk<User>()
    every { Clerk.user } returns user
    coEvery { user.update(any<UpdateParams>()) } returns ClerkResult.success(user)
    coEvery { user.get() } returns ClerkResult.success(user)

    val viewModel = UpdateProfileViewModel()
    viewModel.state.test {
      assertEquals(UpdateProfileViewModel.State.Idle, awaitItem())
      viewModel.save("Jane", "Doe", "jane")
      assertEquals(UpdateProfileViewModel.State.Loading, awaitItem())
      assertEquals(UpdateProfileViewModel.State.Success, awaitItem())
    }
    coVerify(exactly = 1) {
      user.update(UpdateParams(firstName = "Jane", lastName = "Doe", username = "jane"))
    }
    coVerify(exactly = 1) { user.get() }
  }

  @Test
  fun removeProfileImage_withoutUser_emitsAuthenticationError() = runTest {
    every { Clerk.user } returns null

    val viewModel = UpdateProfileViewModel()
    viewModel.state.test {
      assertEquals(UpdateProfileViewModel.State.Idle, awaitItem())
      viewModel.removeProfileImage()
      assertEquals(UpdateProfileViewModel.State.Error("User not authenticated"), awaitItem())
      advanceUntilIdle()
      expectNoEvents()
    }
  }
}
