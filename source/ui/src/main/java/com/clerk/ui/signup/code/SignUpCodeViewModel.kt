package com.clerk.ui.signup.code

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.clerk.api.Clerk
import com.clerk.api.auth.types.Strategy
import com.clerk.api.auth.types.VerificationType
import com.clerk.api.network.serialization.errorMessage
import com.clerk.api.network.serialization.onFailure
import com.clerk.api.network.serialization.onSuccess
import com.clerk.api.signup.emailVerificationStrategyPreferring
import com.clerk.api.signup.sendEmailCode
import com.clerk.api.signup.sendPhoneCode
import com.clerk.api.signup.verifyCode
import com.clerk.ui.auth.AuthenticationViewState
import com.clerk.ui.auth.VerificationUiState
import com.clerk.ui.auth.guardSignUp
import com.clerk.ui.auth.reportFailedCodeAttempt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal class SignUpCodeViewModel : ViewModel() {

  private val _verificationState = MutableStateFlow<VerificationUiState>(VerificationUiState.Idle)
  val verificationState = _verificationState.asStateFlow()

  private val _state = MutableStateFlow<AuthenticationViewState>(AuthenticationViewState.Idle)
  val state = _state.asStateFlow()

  fun prepare(field: SignUpCodeField, preferredEmailStrategy: Strategy? = null) {
    val signUp = Clerk.auth.currentSignUp ?: return
    if (
      field is SignUpCodeField.Email &&
        signUp.emailVerificationStrategyPreferring(preferredEmailStrategy) ==
          Strategy.EmailLink.value
    ) {
      _state.value = AuthenticationViewState.Success.SignUp(signUp)
      return
    }
    viewModelScope.launch {
      val codeSent =
        when (field) {
          is SignUpCodeField.Email -> signUp.sendEmailCode()
          is SignUpCodeField.Phone -> signUp.sendPhoneCode()
        }
      codeSent.onFailure { _state.value = AuthenticationViewState.Error(it.errorMessage) }
    }
  }

  fun attempt(code: String, field: SignUpCodeField) {
    guardSignUp(_state) { signUp ->
      _verificationState.value = VerificationUiState.Verifying
      viewModelScope.launch {
        val verified =
          when (field) {
            is SignUpCodeField.Email -> signUp.verifyCode(code, VerificationType.EMAIL)
            is SignUpCodeField.Phone -> signUp.verifyCode(code, VerificationType.PHONE)
          }
        verified
          .onSuccess {
            _verificationState.value = VerificationUiState.Verified
            _state.value = AuthenticationViewState.Success.SignUp(it)
          }
          .onFailure { reportFailedCodeAttempt(it, _verificationState, _state) }
      }
    }
  }

  fun reset() {
    _state.value = AuthenticationViewState.Idle
  }

  fun resetVerificationState() {
    _verificationState.value = VerificationUiState.Idle
  }
}
