package com.clerk.ui.userprofile.security.password

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.network.serialization.errorMessage
import com.clerk.api.network.serialization.onFailure
import com.clerk.api.network.serialization.onSuccess
import com.clerk.api.user.User
import com.clerk.api.user.reload
import com.clerk.api.user.updatePassword
import com.clerk.ui.core.common.guardUser
import com.clerk.ui.reverification.ReverificationResult
import com.clerk.ui.reverification.Reverifier
import com.clerk.ui.reverification.isReverificationCancelled
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

internal class UserProfileChangePasswordViewModel : ViewModel() {

  private val _state = MutableStateFlow<State>(State.Idle)
  val state = _state.asStateFlow()

  fun resetPassword(
    currentPassword: String?,
    newPassword: String,
    signOutOfOtherSessions: Boolean,
  ) {
    _state.value = State.Loading
    guardUser(userDoesNotExist = { _state.value = State.Error("User does not exist") }) { user ->
      viewModelScope.launch {
        val params =
          User.UpdatePasswordParams(
            currentPassword = currentPassword,
            newPassword = newPassword,
            signOutOfOtherSessions = signOutOfOtherSessions,
          )
        Reverifier.shared
          .resettingPassword(
            to = ReverificationResult.PasswordReset(newPassword, signOutOfOtherSessions)
          )
          .run { reverification ->
            if (reverification?.passwordReset != null) reloadAfterReset(user)
            else user.updatePassword(params)
          }
          .onSuccess { _state.value = State.Success }
          .onFailure { error ->
            _state.value =
              if (error.isReverificationCancelled) State.Idle else State.Error(error.errorMessage)
          }
      }
    }
  }

  private suspend fun reloadAfterReset(user: User): ClerkResult<User, ClerkErrorResponse> =
    when (val reloaded = user.reload()) {
      is ClerkResult.Success -> reloaded
      is ClerkResult.Failure -> ClerkResult.success(user)
    }

  fun resetState() {
    _state.value = State.Idle
  }

  fun clearError(shownMessage: String) {
    _state.update { current ->
      if (current is State.Error && current.message == shownMessage) State.Idle else current
    }
  }

  sealed interface State {
    object Idle : State

    object Loading : State

    object Success : State

    data class Error(val message: String) : State
  }
}
