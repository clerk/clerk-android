package com.clerk.ui.signin.password.forgot

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.clerk.api.Clerk
import com.clerk.api.network.model.factor.Factor
import com.clerk.api.network.serialization.errorMessage
import com.clerk.api.network.serialization.onFailure
import com.clerk.api.network.serialization.onSuccess
import com.clerk.api.resetPasswordFactor
import com.clerk.api.signin.SignIn
import com.clerk.api.sso.OAuthProvider
import com.clerk.api.sso.OAuthResult
import com.clerk.ui.auth.isSSOCancellation
import com.clerk.ui.signin.authenticateWithRedirect
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ForgotPasswordViewModel(
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : ViewModel() {

  private val _state = MutableStateFlow<ResetPasswordViewState>(ResetPasswordViewState.Idle)
  val state = _state.asStateFlow()

  fun signInWithProvider(
    provider: OAuthProvider,
    transferable: Boolean = true,
    unsafeMetadata: Map<String, Any>? = null,
    signIn: SignIn? = Clerk.auth.currentSignIn,
  ) {
    _state.value = ResetPasswordViewState.Loading
    viewModelScope.launch(ioDispatcher) {
      if (signIn == null) {
        withContext(Dispatchers.Main) { _state.value = ResetPasswordViewState.NotStarted }
        return@launch
      }
      authenticateWithRedirect(
          signIn = signIn,
          provider = provider,
          transferable = transferable,
          unsafeMetadata = unsafeMetadata,
        )
        .onSuccess {
          withContext(Dispatchers.Main) {
            _state.value =
              when (val outcome = it.outcome) {
                is OAuthResult.Outcome.SignIn ->
                  ResetPasswordViewState.Success.SignIn(outcome.signIn)
                is OAuthResult.Outcome.SignUp ->
                  ResetPasswordViewState.Success.SignUp(outcome.signUp)
                OAuthResult.Outcome.Empty -> ResetPasswordViewState.Error("Unknown result type")
              }
          }
        }
        .onFailure {
          withContext(Dispatchers.Main) {
            _state.value =
              if (it.isSSOCancellation) {
                ResetPasswordViewState.Idle
              } else {
                ResetPasswordViewState.Error(it.errorMessage)
              }
          }
        }
    }
  }

  fun resetPassword() {
    _state.value = ResetPasswordViewState.Loading
    val signIn = Clerk.auth.currentSignIn
    val resetPasswordFactor = Clerk.auth.currentSignIn?.resetPasswordFactor
    if (signIn == null || resetPasswordFactor == null) {
      _state.value = ResetPasswordViewState.NotStarted
      return
    } else {
      _state.value = ResetPasswordViewState.ResetFactor(resetPasswordFactor)
    }
  }

  fun resetState() {
    _state.value = ResetPasswordViewState.Idle
  }
}

internal sealed interface ResetPasswordViewState {
  data object NotStarted : ResetPasswordViewState

  data object Idle : ResetPasswordViewState

  data object Loading : ResetPasswordViewState

  sealed interface Success : ResetPasswordViewState {
    data class SignIn(val signIn: com.clerk.api.signin.SignIn) : Success

    data class SignUp(val signUp: com.clerk.api.signup.SignUp) : Success
  }

  data class Error(val message: String?) : ResetPasswordViewState

  data class ResetFactor(val factor: Factor) : ResetPasswordViewState
}
