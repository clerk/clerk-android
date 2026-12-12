package com.clerk.ui.signin.alternativemethods

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.clerk.api.Clerk
import com.clerk.api.network.serialization.errorMessage
import com.clerk.api.network.serialization.onFailure
import com.clerk.api.network.serialization.onSuccess
import com.clerk.api.signin.SignIn
import com.clerk.api.sso.OAuthProvider
import com.clerk.api.sso.OAuthResult
import com.clerk.ui.auth.AuthenticationViewState
import com.clerk.ui.auth.isSSOCancellation
import com.clerk.ui.signin.authenticateWithRedirect
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal class AlternativeMethodsViewModel : ViewModel() {

  private val _state = MutableStateFlow<AuthenticationViewState>(AuthenticationViewState.Idle)
  val state = _state.asStateFlow()

  fun signInWithProvider(
    provider: OAuthProvider,
    transferable: Boolean = true,
    unsafeMetadata: Map<String, Any>? = null,
    signIn: SignIn? = Clerk.auth.currentSignIn,
  ) {
    _state.value = AuthenticationViewState.Loading
    viewModelScope.launch {
      if (signIn == null) {
        _state.value = AuthenticationViewState.NotStarted
        return@launch
      }
      authenticateWithRedirect(
          signIn = signIn,
          provider = provider,
          transferable = transferable,
          unsafeMetadata = unsafeMetadata,
        )
        .onSuccess {
          _state.value =
            when (val outcome = it.outcome) {
              is OAuthResult.Outcome.SignIn ->
                AuthenticationViewState.Success.SignIn(outcome.signIn)
              is OAuthResult.Outcome.SignUp ->
                AuthenticationViewState.Success.SignUp(outcome.signUp)
              OAuthResult.Outcome.Empty -> AuthenticationViewState.Error("Unknown result type")
            }
        }
        .onFailure {
          _state.value =
            if (it.isSSOCancellation) {
              AuthenticationViewState.Idle
            } else {
              AuthenticationViewState.Error(it.errorMessage)
            }
        }
    }
  }

  fun resetState() {
    _state.value = AuthenticationViewState.Idle
  }
}
