package com.clerk.ui.reverification

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.clerk.api.auth.types.Strategy
import com.clerk.api.credentials.resolvedCredentialFlowMessage
import com.clerk.api.credentials.shouldSuppressAutomaticCredentialFlowError
import com.clerk.api.credentials.shouldSuppressCredentialFlowError
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.factor.Factor
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.network.serialization.errorMessage
import com.clerk.api.session.Session
import com.clerk.api.session.SessionVerification
import com.clerk.api.session.verifyWithBackupCode
import com.clerk.api.session.verifyWithBiometrics
import com.clerk.api.session.verifyWithEmailCode
import com.clerk.api.session.verifyWithMfaPhoneCode
import com.clerk.api.session.verifyWithPasskey
import com.clerk.api.session.verifyWithPassword
import com.clerk.api.session.verifyWithPhoneCode
import com.clerk.api.session.verifyWithResetPasswordEmailCode
import com.clerk.api.session.verifyWithResetPasswordPhoneCode
import com.clerk.api.session.verifyWithTOTP
import com.clerk.ui.auth.VerificationUiState
import com.clerk.ui.auth.isBiometricCredentialCancellation
import com.clerk.ui.core.error.isIncorrectCode
import com.clerk.ui.core.log.ClerkLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonPrimitive

internal data class ReverificationScreenState(
  val input: String = "",
  val isLoading: Boolean = false,
  val fieldError: String? = null,
  val passwordResetReason: PasswordResetReason? = null,
  val codeState: VerificationUiState = VerificationUiState.Idle,
)

private typealias VerificationResult = ClerkResult<SessionVerification, ClerkErrorResponse>

@Suppress("TooManyFunctions")
internal class ReverificationFactorViewModel(
  private val flow: ReverificationViewModel,
  private val entryId: Int,
  private val factor: Factor,
  private val stage: ReverificationStage,
) : ViewModel() {
  private val _state = MutableStateFlow(ReverificationScreenState())
  val state: StateFlow<ReverificationScreenState> = _state.asStateFlow()

  private var attemptedAutomatically = false
  private var latestCodeCheck = 0
  private var codeTypedDuringCheck: String? = null

  fun updateInput(value: String) {
    _state.update { it.copy(input = value, fieldError = null, passwordResetReason = null) }
  }

  fun verifyPassword() {
    val password = _state.value.input
    submit({ it.verifyWithPassword(password) }) { failure ->
      if (_state.value.input != password) return@submit
      _state.update {
        it.copy(
          fieldError = failure.errorMessage,
          passwordResetReason =
            PasswordResetReason.of(failure).takeIf { flow.resetPasswordFactor != null },
        )
      }
    }
  }

  fun verifyBackupCode() {
    val input = _state.value.input
    submit({ it.verifyWithBackupCode(input.trim()) }) { failure ->
      if (_state.value.input != input) return@submit
      _state.update { it.copy(fieldError = failure.errorMessage) }
    }
  }

  fun verifyWithCredential() = verifyWithCredential(automatic = false)

  fun attemptAutomatically() {
    if (attemptedAutomatically) return
    attemptedAutomatically = true
    verifyWithCredential(automatic = true)
  }

  private fun verifyWithCredential(automatic: Boolean) {
    val usesBiometrics = factor.strategyType == Strategy.TrustedDevice
    submit({ session ->
      flow.forgetCodeChallenge()
      if (usesBiometrics) {
        session.verifyWithBiometrics(level = stage.level).also {
          if (it is ClerkResult.Failure) flow.refreshBiometricAvailability()
        }
      } else {
        session.verifyWithPasskey(level = stage.level)
      }
    }) { failure ->
      val quiet =
        when {
          usesBiometrics -> failure.isBiometricCredentialCancellation
          automatic -> failure.shouldSuppressAutomaticCredentialFlowError
          else -> failure.shouldSuppressCredentialFlowError
        }
      if (!quiet) {
        ClerkLog.e("Failed to reverify with ${factor.strategy}: ${failure.errorMessage}")
        flow.showError(
          if (usesBiometrics) failure.errorMessage else failure.resolvedCredentialFlowMessage,
          fromEntryId = entryId,
        )
      }
    }
  }

  private fun submit(
    request: suspend (Session) -> VerificationResult,
    onFailure: (ClerkResult.Failure<ClerkErrorResponse>) -> Unit,
  ) {
    if (_state.value.isLoading) return
    _state.update { it.copy(isLoading = true) }
    viewModelScope.launch {
      try {
        val result = flow.attemptOutlivingScreen(request = request)
        if (result is ClerkResult.Failure) onFailure(result)
      } finally {
        _state.update { it.copy(isLoading = false) }
      }
    }
  }

  fun sendCodeIfNeeded() {
    if (flow.sendCodeIfNeeded(factor, stage, entryId)) resetCodeState()
  }

  fun resendCode() {
    resetCodeState()
    flow.sendCode(factor, stage, entryId)
  }

  fun updateCode(code: String) {
    if (_state.value.codeState == VerificationUiState.IncorrectCode) resetCodeState()
    if (code.length == CODE_LENGTH) verifyCode(code) else codeTypedDuringCheck = null
  }

  fun resetCodeState() {
    latestCodeCheck++
    codeTypedDuringCheck = null
    _state.update { it.copy(codeState = VerificationUiState.Idle) }
  }

  fun verifyCode(code: String) {
    if (_state.value.codeState == VerificationUiState.Verifying) {
      codeTypedDuringCheck = code
      return
    }
    codeTypedDuringCheck = null
    val check = ++latestCodeCheck
    _state.update { it.copy(codeState = VerificationUiState.Verifying) }
    val newPassword = flow.state.value.newPassword
    viewModelScope.launch {
      val passwordReset =
        if (factor.isResetPasswordFactor) {
          ReverificationResult.PasswordReset(
            newPassword.password,
            newPassword.signOutOfOtherSessions,
          )
        } else {
          null
        }
      val result =
        flow.attemptOutlivingScreen(passwordReset) { session ->
          attemptCode(session, code, newPassword).also { rejectNewPassword(it, newPassword) }
        }
      if (check != latestCodeCheck) return@launch
      when (result) {
        null -> resetCodeState()
        is ClerkResult.Success ->
          _state.update { it.copy(codeState = VerificationUiState.Verified) }
        is ClerkResult.Failure -> onCodeFailure(result, code)
      }
    }
  }

  private fun rejectNewPassword(result: VerificationResult?, newPassword: NewPasswordState) {
    if (result !is ClerkResult.Failure || !result.rejectsNewPassword) return
    flow.rejectNewPassword(result.errorMessage, newPassword.password, fromEntryId = entryId)
  }

  private val ClerkResult.Failure<ClerkErrorResponse>.rejectsNewPassword: Boolean
    get() = factor.isResetPasswordFactor && paramName == "password"

  private fun onCodeFailure(failure: ClerkResult.Failure<ClerkErrorResponse>, code: String) {
    val correctedCode = codeTypedDuringCheck?.takeIf { it != code }
    when {
      failure.rejectsNewPassword -> resetCodeState()
      failure.isIncorrectCode && correctedCode != null -> {
        resetCodeState()
        verifyCode(correctedCode)
      }
      failure.isIncorrectCode ->
        _state.update { it.copy(codeState = VerificationUiState.IncorrectCode) }
      else -> {
        resetCodeState()
        flow.showError(failure.errorMessage, fromEntryId = entryId)
      }
    }
  }

  private suspend fun attemptCode(
    session: Session,
    code: String,
    newPassword: NewPasswordState,
  ): VerificationResult? =
    when (factor.strategyType) {
      Strategy.EmailCode -> session.verifyWithEmailCode(code)
      Strategy.PhoneCode ->
        if (stage == ReverificationStage.SECOND_FACTOR) {
          session.verifyWithMfaPhoneCode(code)
        } else {
          session.verifyWithPhoneCode(code)
        }
      Strategy.Totp -> session.verifyWithTOTP(code)
      Strategy.ResetPasswordEmailCode ->
        session.verifyWithResetPasswordEmailCode(
          code,
          newPassword.password,
          newPassword.signOutOfOtherSessions,
        )
      Strategy.ResetPasswordPhoneCode ->
        session.verifyWithResetPasswordPhoneCode(
          code,
          newPassword.password,
          newPassword.signOutOfOtherSessions,
        )
      else -> null
    }
}

private val ClerkResult.Failure<ClerkErrorResponse>.paramName: String?
  get() =
    (error?.errors?.firstOrNull()?.meta?.get("param_name") as? JsonPrimitive)
      ?.takeIf { it.isString }
      ?.content

private const val CODE_LENGTH = 6
