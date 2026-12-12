package com.clerk.ui.userprofile.security

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.clerk.api.Clerk
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.network.serialization.errorMessage
import com.clerk.api.network.serialization.onFailure
import com.clerk.api.network.serialization.onSuccess
import com.clerk.api.session.Session
import com.clerk.api.session.isThisDevice
import com.clerk.api.session.revoke
import com.clerk.api.user.activeSessions
import com.clerk.ui.core.common.guardUser
import com.clerk.ui.reverification.isReverificationCancelled
import com.clerk.ui.reverification.reverify
import com.clerk.ui.reverification.withRetryFlag
import com.clerk.ui.userprofile.security.device.sortedForDeviceDisplay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

private const val INVALID_ACTION_FOR_SESSION = "invalid_action_for_session"

internal class UserProfileSecurityViewModel : ViewModel() {

  private val _state = MutableStateFlow<State>(State.Idle)
  val state = _state.asStateFlow()

  private val signedOutSessionIds = mutableSetOf<String>()
  private var loadGeneration = 0

  init {
    loadSessions()
  }

  fun loadSessions() {
    _state.value = State.Loading
    guardUser({}) { user ->
      val generation = ++loadGeneration
      viewModelScope.launch {
        user
          .activeSessions()
          .onSuccess { if (generation == loadGeneration) showSessions(it) }
          .onFailure {
            if (generation == loadGeneration) _state.value = State.Error(it.errorMessage)
          }
      }
    }
  }

  fun signOut(session: Session, onError: (String?) -> Unit) {
    val signingOutThisDevice = session.isThisDevice
    viewModelScope.launch {
      var signedOutByReverification = false
      Clerk.reverify(
          withRetryFlag { isRetry ->
            val result = session.revoke()
            if (isRetry && !signingOutThisDevice && result.isInvalidActionForSession) {
              signedOutByReverification = true
              ClerkResult.success(session)
            } else {
              result
            }
          }
        )
        .onSuccess {
          removeSession(session)
          if (signedOutByReverification) loadSessions()
        }
        .onFailure { if (!it.isReverificationCancelled) onError(it.errorMessage) }
    }
  }

  private fun showSessions(sessions: List<Session>) {
    _state.value =
      State.Success(sessions.filterNot { it.id in signedOutSessionIds }.sortedForDeviceDisplay())
  }

  private fun removeSession(session: Session) {
    signedOutSessionIds += session.id
    val current = _state.value
    if (current is State.Success) {
      _state.value = State.Success(current.sessions.filterNot { it.id == session.id })
    }
  }

  private val ClerkResult<Session, ClerkErrorResponse>.isInvalidActionForSession: Boolean
    get() =
      (this as? ClerkResult.Failure)?.error?.errors?.firstOrNull()?.code ==
        INVALID_ACTION_FOR_SESSION

  sealed interface State {
    data object Idle : State

    data object Loading : State

    data class Error(val message: String) : State

    data class Success(val sessions: List<Session>) : State
  }
}
