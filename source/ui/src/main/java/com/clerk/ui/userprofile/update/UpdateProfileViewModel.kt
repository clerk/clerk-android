package com.clerk.ui.userprofile.update

import android.content.ContentResolver
import android.graphics.Bitmap
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.clerk.api.Clerk
import com.clerk.api.network.serialization.errorMessage
import com.clerk.api.network.serialization.flatMap
import com.clerk.api.network.serialization.onFailure
import com.clerk.api.network.serialization.onSuccess
import com.clerk.api.user.User
import com.clerk.api.user.deleteProfileImage
import com.clerk.api.user.get
import com.clerk.api.user.setProfileImage
import com.clerk.api.user.update
import com.clerk.ui.core.common.guardUser
import com.clerk.ui.reverification.isReverificationCancelled
import com.clerk.ui.reverification.reverify
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class UpdateProfileViewModel(
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : ViewModel() {

  private val _state = MutableStateFlow<State>(State.Idle)
  val state = _state.asStateFlow()

  fun removeProfileImage() {
    guardUser({ _state.value = State.Error("User not authenticated") }) { user ->
      viewModelScope.launch {
        _state.value = State.Loading
        user
          .deleteProfileImage()
          .onFailure {
            _state.value = State.Error("Failed to delete profile image: ${it.errorMessage}")
          }
          .onSuccess {
            user
              .get()
              .onFailure {
                _state.value = State.Error("Failed to refresh user: ${it.errorMessage}")
              }
              .onSuccess { refreshed -> _state.value = State.Success }
          }
      }
    }
  }

  fun uploadProfileImage(file: File) {
    guardUser({ _state.value = State.Error("User not authenticated") }) { user ->
      viewModelScope.launch {
        _state.value = State.Loading
        uploadProfileImage(user, file)
      }
    }
  }

  fun uploadProfileImage(contentResolver: ContentResolver, cacheDir: File, uri: Uri) {
    uploadCachedImage {
      copyImageToCache(cacheDir) { file -> copyImage(contentResolver, uri, file) }
    }
  }

  fun uploadProfileImage(cacheDir: File, bitmap: Bitmap) {
    uploadCachedImage { copyImageToCache(cacheDir) { file -> writeBitmap(bitmap, file) } }
  }

  private fun uploadCachedImage(copyToCache: () -> File?) {
    guardUser({ _state.value = State.Error("User not authenticated") }) { user ->
      viewModelScope.launch {
        _state.value = State.Loading
        val pickedSessionId = Clerk.session?.id
        var copy: File? = null
        try {
          withContext(ioDispatcher) { copy = copyToCache() }
          val file = copy
          when {
            file == null -> _state.value = State.ImageUnreadable
            Clerk.session?.id != pickedSessionId -> _state.value = State.Idle
            else -> uploadProfileImage(user, file)
          }
        } finally {
          copy?.parentFile?.let { directory ->
            withContext(NonCancellable + ioDispatcher) { directory.deleteRecursively() }
          }
        }
      }
    }
  }

  private suspend fun uploadProfileImage(user: User, file: File) {
    user
      .setProfileImage(file)
      .onFailure { _state.value = State.Error("Failed to set profile image: ${it.errorMessage}") }
      .onSuccess {
        user
          .get()
          .onFailure { _state.value = State.Error("Failed to refresh user: ${it.errorMessage}") }
          .onSuccess { refreshed -> _state.value = State.Success }
      }
  }

  private fun copyImageToCache(cacheDir: File, write: (File) -> Boolean): File? {
    val directory = createTempDirectory(cacheDir) ?: return null
    val file = File(directory, PROFILE_IMAGE_FILE_NAME)
    var copied = false
    try {
      copied = write(file)
    } finally {
      if (!copied) directory.deleteRecursively()
    }
    return file.takeIf { copied }
  }

  fun save(firstName: String?, lastName: String?, username: String?) {
    _state.value = State.Loading
    guardUser({ _state.value = State.Error("User not authenticated") }) { user ->
      viewModelScope.launch {
        val params =
          User.UpdateParams(firstName = firstName, lastName = lastName, username = username)
        Clerk.reverify { user.update(params) }
          .flatMap { user.get() }
          .onFailure {
            _state.value =
              if (it.isReverificationCancelled) {
                State.Idle
              } else {
                State.Error("Failed to update profile: ${it.errorMessage}")
              }
          }
          .onSuccess { _state.value = State.Success }
      }
    }
  }

  fun reset() {
    _state.value = State.Idle
  }

  fun clearError(shown: State) {
    _state.update { current -> if (current == shown && current.isError) State.Idle else current }
  }

  private val State.isError: Boolean
    get() = this is State.Error || this == State.ImageUnreadable

  private fun createTempDirectory(cacheDir: File): File? =
    try {
      File.createTempFile(PROFILE_IMAGE_PREFIX, "", cacheDir).let { marker ->
        marker.delete()
        marker.takeIf { it.mkdir() }
      }
    } catch (_: IOException) {
      null
    }

  private companion object {
    const val PROFILE_IMAGE_PREFIX = "profile-image-"
    const val PROFILE_IMAGE_FILE_NAME = "image.png"
  }

  sealed interface State {
    data object Idle : State

    data object Loading : State

    data object Success : State

    data object ImageUnreadable : State

    data class Error(val message: String) : State
  }
}

private fun copyImage(contentResolver: ContentResolver, uri: Uri, file: File): Boolean =
  try {
    contentResolver.openInputStream(uri)?.use { input ->
      file.outputStream().use { output -> input.copyTo(output) }
      true
    } ?: false
  } catch (_: IOException) {
    false
  } catch (_: SecurityException) {
    false
  }

private fun writeBitmap(bitmap: Bitmap, file: File): Boolean =
  try {
    file.outputStream().use { output ->
      bitmap.compress(Bitmap.CompressFormat.PNG, PNG_QUALITY, output)
    }
  } catch (_: IOException) {
    false
  }

private const val PNG_QUALITY = 100
