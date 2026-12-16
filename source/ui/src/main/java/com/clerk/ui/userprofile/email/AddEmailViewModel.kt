package com.clerk.ui.userprofile.email

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.clerk.api.Clerk
import com.clerk.api.emailaddress.EmailAddress
import com.clerk.api.network.serialization.errorMessage
import com.clerk.api.network.serialization.onFailure
import com.clerk.api.network.serialization.onSuccess
import com.clerk.api.user.createEmailAddress
import com.clerk.ui.core.common.guardUser
import com.clerk.ui.reverification.isReverificationCancelled
import com.clerk.ui.reverification.reverify
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

private const val ADD_EMAIL_IMMUTABLE_MESSAGE =
  "Email addresses cannot be changed for this application."

internal class AddEmailViewModel(private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO) :
  ViewModel() {

  private val _state = MutableStateFlow<State>(State.Idle)
  val state = _state.asStateFlow()

  fun addEmail(email: String) {
    if (Clerk.isEmailImmutable) {
      _state.value = State.Error(ADD_EMAIL_IMMUTABLE_MESSAGE)
      return
    }
    _state.value = State.Loading
    guardUser(userDoesNotExist = { _state.value = State.Error("No current user found") }) { user ->
      viewModelScope.launch(ioDispatcher) {
        Clerk.reverify { user.createEmailAddress(email) }
          .onSuccess { _state.value = State.Success(it) }
          .onFailure {
            _state.value =
              if (it.isReverificationCancelled) State.Idle else State.Error(it.errorMessage)
          }
      }
    }
  }

  fun resetState() {
    _state.value = State.Idle
  }

  sealed interface State {
    data object Idle : State

    data object Loading : State

    data class Success(val emailAddress: EmailAddress) : State

    data class Error(val message: String?) : State
  }
}
