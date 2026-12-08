package com.clerk.ui.reverification

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.clerk.api.Clerk
import com.clerk.api.auth.types.Strategy
import com.clerk.api.credentials.resolvedCredentialFlowMessage
import com.clerk.api.credentials.shouldSuppressAutomaticCredentialFlowError
import com.clerk.api.credentials.shouldSuppressCredentialFlowError
import com.clerk.api.network.model.error.ClerkErrorResponse
import com.clerk.api.network.model.factor.Factor
import com.clerk.api.network.serialization.ClerkResult
import com.clerk.api.network.serialization.errorMessage
import com.clerk.api.session.GetTokenOptions
import com.clerk.api.session.Session
import com.clerk.api.session.SessionVerification
import com.clerk.api.session.fetchToken
import com.clerk.api.session.sendEmailCode
import com.clerk.api.session.sendMfaPhoneCode
import com.clerk.api.session.sendPhoneCode
import com.clerk.api.session.sendResetPasswordEmailCode
import com.clerk.api.session.sendResetPasswordPhoneCode
import com.clerk.api.session.startVerification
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
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive

internal sealed interface ReverificationPhase {
  data object Starting : ReverificationPhase

  data object Ready : ReverificationPhase

  data class Failed(val message: String) : ReverificationPhase

  data class Complete(val sessionId: String) : ReverificationPhase
}

internal data class ReverificationScreenState(
  val isLoading: Boolean = false,
  val fieldError: String? = null,
  val passwordResetReason: PasswordResetReason? = null,
  val codeState: VerificationUiState = VerificationUiState.Idle,
)

internal data class NewPasswordState(
  val password: String = "",
  val confirmation: String = "",
  val signOutOfOtherSessions: Boolean = false,
  val error: String? = null,
)

internal data class ReverificationUiState(
  val phase: ReverificationPhase = ReverificationPhase.Starting,
  val backStack: List<ReverificationDestination> = emptyList(),
  val screen: ReverificationScreenState = ReverificationScreenState(),
  val newPassword: NewPasswordState = NewPasswordState(),
  val secretInput: Map<ReverificationDestination, String> = emptyMap(),
  val errorMessage: String? = null,
)

@Suppress("TooManyFunctions")
internal class ReverificationViewModel(
  private val level: SessionVerification.Level,
  private val sessionId: String?,
  private val currentSession: () -> Session? = { Clerk.session },
  private val prefersPassword: () -> Boolean = { Clerk.prefersPasswordSignIn },
  private val hasLocalBiometricCredential: () -> Boolean = {
    Clerk.biometricCredentials.currentUserCanReverifyLocally()
  },
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
  private val _state = MutableStateFlow(ReverificationUiState())
  val state: StateFlow<ReverificationUiState> = _state.asStateFlow()

  private val screen: ReverificationScreenState
    get() = _state.value.screen

  private var session: Session? = null
  private var verification: SessionVerification? = null
  private var biometricAvailable = false
  private val challengeOrder = Mutex()
  private var challengeGeneration = 0
  private var currentCodeChallenge: String? = null
  private var latestSubmission = 0
  private var shownStage: ReverificationStage? = null
  private val automaticAttempts = mutableSetOf<ReverificationDestination>()

  init {
    viewModelScope.launch { start() }
  }

  private suspend fun start() {
    val session = currentSession()?.takeIf { it.id == sessionId } ?: return
    this.session = session
    biometricAvailable = withContext(ioDispatcher) { hasLocalBiometricCredential() }
    when (val result = session.startVerification(level)) {
      is ClerkResult.Success -> handle(result.value)
      is ClerkResult.Failure -> {
        ClerkLog.e("Failed to start reverification: ${result.errorMessage}")
        setPhase(ReverificationPhase.Failed(result.errorMessage))
      }
    }
  }

  private suspend fun handle(verification: SessionVerification) {
    this.verification = verification
    when (verification.status) {
      SessionVerification.Status.NEEDS_FIRST_FACTOR ->
        if (shownStage == null) showStage(ReverificationStage.FIRST_FACTOR)
      SessionVerification.Status.NEEDS_SECOND_FACTOR -> showStage(ReverificationStage.SECOND_FACTOR)
      SessionVerification.Status.COMPLETE -> {
        val session = session ?: return
        session.fetchToken(GetTokenOptions(skipCache = true))
        setPhase(ReverificationPhase.Complete(session.id))
      }
      SessionVerification.Status.UNKNOWN ->
        setPhase(ReverificationPhase.Failed(UNKNOWN_STATUS_MESSAGE))
    }
  }

  private fun showStage(stage: ReverificationStage) {
    if (shownStage == stage) return
    shownStage = stage
    latestSubmission++
    val root =
      ReverificationFactors.startingFactor(availableFactors(stage), stage, prefersPassword())?.let {
        ReverificationDestination.FactorEntry(it, stage)
      } ?: ReverificationDestination.GetHelp
    _state.update { it.withBackStack(listOf(root)).copy(phase = ReverificationPhase.Ready) }
  }

  private fun setPhase(phase: ReverificationPhase) {
    _state.update { it.copy(phase = phase) }
  }

  private fun setScreen(transform: (ReverificationScreenState) -> ReverificationScreenState) {
    _state.update { it.copy(screen = transform(it.screen)) }
  }

  private val topDestination: ReverificationDestination?
    get() = _state.value.backStack.lastOrNull()

  private fun setScreenWhileOn(
    destination: ReverificationDestination?,
    transform: (ReverificationScreenState) -> ReverificationScreenState,
  ) {
    _state.update {
      if (it.backStack.lastOrNull() == destination) it.copy(screen = transform(it.screen)) else it
    }
  }

  fun availableFactors(stage: ReverificationStage): List<Factor> {
    val factors =
      when (stage) {
        ReverificationStage.FIRST_FACTOR -> verification?.supportedFirstFactors
        ReverificationStage.SECOND_FACTOR -> verification?.supportedSecondFactors
      }
    return ReverificationFactors.usable(factors.orEmpty(), stage, biometricAvailable)
  }

  fun alternativeFactors(currentFactor: Factor, stage: ReverificationStage): List<Factor> =
    availableFactors(stage).filter { it != currentFactor }

  val resetPasswordFactor: Factor?
    get() = ReverificationFactors.resetPasswordFactor(verification?.supportedFirstFactors.orEmpty())

  fun navigate(destination: ReverificationDestination) {
    _state.update {
      val earlier = it.backStack.indexOf(destination)
      it.withBackStack(
        if (earlier >= 0) it.backStack.take(earlier + 1) else it.backStack + destination
      )
    }
  }

  fun navigateBack(): Boolean {
    if (_state.value.backStack.size <= 1) return false
    _state.update { it.withBackStack(it.backStack.dropLast(1)) }
    return true
  }

  fun updateSecretInput(destination: ReverificationDestination, value: String) {
    _state.update {
      it.copy(
        secretInput = it.secretInput + (destination to value),
        screen = it.screen.copy(fieldError = null, passwordResetReason = null),
      )
    }
  }

  fun resetCodeState() {
    setScreen { it.copy(codeState = VerificationUiState.Idle) }
  }

  fun clearError() {
    _state.update { it.copy(errorMessage = null) }
  }

  fun updateNewPassword(value: String) {
    updateNewPasswordState { it.copy(password = value, error = null) }
  }

  fun updateNewPasswordConfirmation(value: String) {
    updateNewPasswordState { it.copy(confirmation = value) }
  }

  fun updateSignOutOfOtherSessions(value: Boolean) {
    updateNewPasswordState { it.copy(signOutOfOtherSessions = value) }
  }

  private fun updateNewPasswordState(transform: (NewPasswordState) -> NewPasswordState) {
    _state.update { it.copy(newPassword = transform(it.newPassword)) }
  }

  private fun showError(message: String) {
    _state.update { it.copy(errorMessage = message) }
  }

  fun verifyPassword(password: String) = runOnce { session, submission ->
    when (val result = session.verifyWithPassword(password)) {
      is ClerkResult.Success -> {
        submission.updateScreen { ReverificationScreenState() }
        handle(result.value)
      }
      is ClerkResult.Failure ->
        submission.updateScreen {
          ReverificationScreenState(
            fieldError = result.errorMessage,
            passwordResetReason =
              PasswordResetReason.of(result).takeIf { resetPasswordFactor != null },
          )
        }
    }
  }

  fun verifyBackupCode(code: String) = runOnce { session, submission ->
    when (val result = session.verifyWithBackupCode(code.trim())) {
      is ClerkResult.Success -> {
        submission.updateScreen { ReverificationScreenState() }
        handle(result.value)
      }
      is ClerkResult.Failure ->
        submission.updateScreen {
          ReverificationScreenState(fieldError = result.errorMessage)
        }
    }
  }

  fun sendCodeIfNeeded(factor: Factor, stage: ReverificationStage) {
    if (factor.strategyType == Strategy.Totp) return
    if (currentCodeChallenge == codeKey(factor, stage)) return
    sendCode(factor, stage)
  }

  fun sendCode(factor: Factor, stage: ReverificationStage) {
    val session = session ?: return
    val key = codeKey(factor, stage)
    val generation = startChallenge(codeChallenge = key)
    resetCodeState()
    viewModelScope.launch {
      val result = challengeOrder.withLock {
        if (challengeGeneration == generation) prepare(session, factor, stage) else null
      }
      if (result is ClerkResult.Failure) {
        if (challengeGeneration == generation) currentCodeChallenge = null
        ClerkLog.e("Failed to send a reverification code: ${result.errorMessage}")
        showError(result.errorMessage)
      }
    }
  }

  private fun startChallenge(codeChallenge: String?): Int {
    currentCodeChallenge = codeChallenge
    return ++challengeGeneration
  }

  fun verifyCode(factor: Factor, stage: ReverificationStage, code: String) {
    val session = session ?: return
    if (screen.codeState == VerificationUiState.Verifying) return
    setScreen { it.copy(codeState = VerificationUiState.Verifying) }
    val submission = submit()
    viewModelScope.launch {
      val newPassword = _state.value.newPassword
      when (val result = attemptCode(session, factor, stage, code, newPassword)) {
        null -> submission.updateScreen { it.copy(codeState = VerificationUiState.Idle) }
        is ClerkResult.Success -> {
          submission.updateScreen { it.copy(codeState = VerificationUiState.Verified) }
          handle(result.value)
        }
        is ClerkResult.Failure -> onCodeFailure(factor, submission, result)
      }
    }
  }

  private fun onCodeFailure(
    factor: Factor,
    submission: Submission,
    failure: ClerkResult.Failure<ClerkErrorResponse>,
  ) {
    if (!submission.isLatest) return
    when {
      factor.isResetPasswordFactor && failure.paramName == "password" -> {
        updateNewPasswordState { it.copy(error = failure.errorMessage) }
        if (submission.isOnTop) navigateBack()
      }
      failure.isIncorrectCode ->
        submission.updateScreen { it.copy(codeState = VerificationUiState.IncorrectCode) }
      else -> {
        submission.updateScreen { it.copy(codeState = VerificationUiState.Idle) }
        showError(failure.errorMessage)
      }
    }
  }

  fun verifyWithCredential(factor: Factor, stage: ReverificationStage) {
    verifyWithCredential(factor, stage, automatic = false)
  }

  fun attemptAutomatically(factor: Factor, stage: ReverificationStage) {
    if (!automaticAttempts.add(ReverificationDestination.FactorEntry(factor, stage))) return
    verifyWithCredential(factor, stage, automatic = true)
  }

  private fun verifyWithCredential(
    factor: Factor,
    stage: ReverificationStage,
    automatic: Boolean,
  ) = runOnce { session, _ ->
    startChallenge(codeChallenge = null)
    val usesBiometrics = factor.strategyType == Strategy.TrustedDevice
    val result =
      if (usesBiometrics) {
        session.verifyWithBiometrics(level = stage.level)
      } else {
        session.verifyWithPasskey(level = stage.level)
      }
    when (result) {
      is ClerkResult.Success -> handle(result.value)
      is ClerkResult.Failure -> {
        val quiet =
          when {
            usesBiometrics -> result.isBiometricCredentialCancellation
            automatic -> result.shouldSuppressAutomaticCredentialFlowError
            else -> result.shouldSuppressCredentialFlowError
          }
        if (!quiet) {
          ClerkLog.e("Failed to reverify with ${factor.strategy}: ${result.errorMessage}")
          showError(
            if (usesBiometrics) result.errorMessage else result.resolvedCredentialFlowMessage
          )
        }
      }
    }
  }

  private fun runOnce(action: suspend (Session, Submission) -> Unit) {
    val session = session ?: return
    if (screen.isLoading) return
    setScreen { it.copy(isLoading = true) }
    val submission = submit()
    viewModelScope.launch {
      try {
        action(session, submission)
      } finally {
        submission.updateScreen { it.copy(isLoading = false) }
      }
    }
  }

  private fun submit() = Submission(++latestSubmission, topDestination)

  private inner class Submission(
    private val id: Int,
    private val destination: ReverificationDestination?,
  ) {
    val isLatest: Boolean
      get() = latestSubmission == id

    val isOnTop: Boolean
      get() = isLatest && topDestination == destination

    fun updateScreen(transform: (ReverificationScreenState) -> ReverificationScreenState) {
      if (isLatest) setScreenWhileOn(destination, transform)
    }
  }

  private suspend fun prepare(
    session: Session,
    factor: Factor,
    stage: ReverificationStage,
  ): ClerkResult<SessionVerification, ClerkErrorResponse>? {
    val emailAddressId = factor.emailAddressId.orEmpty()
    val phoneNumberId = factor.phoneNumberId.orEmpty()
    return when (factor.strategyType) {
      Strategy.EmailCode -> session.sendEmailCode(emailAddressId)
      Strategy.PhoneCode ->
        if (stage == ReverificationStage.SECOND_FACTOR) {
          session.sendMfaPhoneCode(phoneNumberId)
        } else {
          session.sendPhoneCode(phoneNumberId)
        }
      Strategy.ResetPasswordEmailCode -> session.sendResetPasswordEmailCode(emailAddressId)
      Strategy.ResetPasswordPhoneCode -> session.sendResetPasswordPhoneCode(phoneNumberId)
      else -> null
    }
  }

  private suspend fun attemptCode(
    session: Session,
    factor: Factor,
    stage: ReverificationStage,
    code: String,
    newPassword: NewPasswordState,
  ): ClerkResult<SessionVerification, ClerkErrorResponse>? =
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

  private fun codeKey(factor: Factor, stage: ReverificationStage): String =
    listOf(verification?.id.orEmpty(), stage.name, factor.strategy, factor.safeIdentifier.orEmpty())
      .joinToString(":")

  private companion object {
    const val UNKNOWN_STATUS_MESSAGE = "Clerk returned a reverification status it doesn't know."
  }
}

private fun ReverificationUiState.withBackStack(backStack: List<ReverificationDestination>) =
  copy(
    backStack = backStack,
    screen = ReverificationScreenState(),
    secretInput = secretInput.filterKeys { it in backStack },
    newPassword =
      if (backStack.any { it is ReverificationDestination.NewPassword }) newPassword
      else NewPasswordState(),
  )

private val ClerkResult.Failure<ClerkErrorResponse>.paramName: String?
  get() =
    (error?.errors?.firstOrNull()?.meta?.get("param_name") as? JsonPrimitive)
      ?.takeIf { it.isString }
      ?.content
