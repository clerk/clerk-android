package com.clerk.ui.reverification

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.clerk.api.Clerk
import com.clerk.api.auth.types.Strategy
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
import com.clerk.ui.core.log.ClerkLog
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal sealed interface ReverificationPhase {
  data object Starting : ReverificationPhase

  data object Ready : ReverificationPhase

  data class Failed(val message: String) : ReverificationPhase

  data class Complete(val sessionId: String, val result: ReverificationResult) : ReverificationPhase
}

internal data class ReverificationEntry(val id: Int, val destination: ReverificationDestination)

internal data class NewPasswordState(
  val password: String = "",
  val confirmation: String = "",
  val signOutOfOtherSessions: Boolean = false,
  val error: String? = null,
)

internal data class ReverificationUiState(
  val phase: ReverificationPhase = ReverificationPhase.Starting,
  val backStack: List<ReverificationEntry> = emptyList(),
  val newPassword: NewPasswordState = NewPasswordState(),
  val resetsWithCallersPassword: Boolean = false,
  val errorMessage: String? = null,
)

@Suppress("TooManyFunctions")
internal class ReverificationViewModel(
  private val level: SessionVerification.Level,
  private val sessionId: String?,
  callerPasswordReset: ReverificationResult.PasswordReset? = null,
  private val currentSession: () -> Session? = { Clerk.session },
  private val prefersPassword: () -> Boolean = { Clerk.prefersPasswordSignIn },
  private val hasLocalBiometricCredential: () -> Boolean = {
    Clerk.biometricCredentials.currentUserCanReverifyLocally()
  },
  private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
  val callerChoseNewPassword = callerPasswordReset != null
  private val emptyNewPassword =
    NewPasswordState(signOutOfOtherSessions = callerPasswordReset?.signOutOfOtherSessions == true)
  private val callersNewPassword = callerPasswordReset?.let {
    emptyNewPassword.copy(password = it.newPassword, confirmation = it.newPassword)
  }
  private val _state =
    MutableStateFlow(
      ReverificationUiState(
        newPassword = callersNewPassword ?: emptyNewPassword,
        resetsWithCallersPassword = callerChoseNewPassword,
      )
    )
  val state: StateFlow<ReverificationUiState> = _state.asStateFlow()

  private var session: Session? = null
  private var verification: SessionVerification? = null
  private var biometricAvailable = false
  private var shownStage: ReverificationStage? = null
  private var nextEntryId = 0
  private val challengeOrder = Mutex()
  private var challengeGeneration = 0
  private var currentCodeChallenge: String? = null
  private var passwordReset: ReverificationResult.PasswordReset? = null
  private var passwordResetReason: PasswordResetReason? = null

  init {
    viewModelScope.launch { start() }
  }

  private suspend fun start() {
    val session = currentSession()?.takeIf { it.id == sessionId } ?: return
    this.session = session
    refreshBiometricAvailability()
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
      SessionVerification.Status.NEEDS_SECOND_FACTOR -> {
        if (shownStage != ReverificationStage.SECOND_FACTOR) refreshBiometricAvailability()
        showStage(ReverificationStage.SECOND_FACTOR)
      }
      SessionVerification.Status.COMPLETE -> {
        val session = session ?: return
        session.fetchToken(GetTokenOptions(skipCache = true))
        setPhase(ReverificationPhase.Complete(session.id, ReverificationResult(passwordReset)))
      }
      SessionVerification.Status.UNKNOWN ->
        setPhase(ReverificationPhase.Failed(UNKNOWN_STATUS_MESSAGE))
    }
  }

  private fun showStage(stage: ReverificationStage) {
    if (shownStage == stage) return
    shownStage = stage
    val root =
      ReverificationFactors.startingFactor(availableFactors(stage), stage, prefersPassword())?.let {
        ReverificationDestination.FactorEntry(it, stage)
      } ?: ReverificationDestination.GetHelp
    _state.update {
      it
        .withBackStack(freshNewPassword(it), listOf(entry(root)))
        .copy(phase = ReverificationPhase.Ready)
    }
  }

  suspend fun refreshBiometricAvailability() {
    biometricAvailable = withContext(ioDispatcher) { hasLocalBiometricCredential() }
  }

  private fun setPhase(phase: ReverificationPhase) {
    _state.update { it.copy(phase = phase) }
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
    _state.update { it.withBackStack(freshNewPassword(it), it.backStack + entry(destination)) }
  }

  fun navigateBack(): Boolean {
    if (_state.value.backStack.size <= 1) return false
    _state.update { it.withBackStack(freshNewPassword(it), it.backStack.dropLast(1)) }
    return true
  }

  fun startPasswordReset(resetFactor: Factor, reason: PasswordResetReason) {
    passwordResetReason = reason
    navigate(
      if (_state.value.resetsWithCallersPassword) {
        ReverificationDestination.FactorEntry(resetFactor, ReverificationStage.FIRST_FACTOR)
      } else {
        ReverificationDestination.NewPassword(resetFactor, reason)
      }
    )
  }

  private fun freshNewPassword(state: ReverificationUiState): NewPasswordState =
    callersNewPassword?.takeIf { state.resetsWithCallersPassword } ?: emptyNewPassword

  private fun entry(destination: ReverificationDestination) =
    ReverificationEntry(nextEntryId++, destination)

  fun clearError() {
    _state.update { it.copy(errorMessage = null) }
  }

  fun showError(message: String, fromEntryId: Int) {
    if (_state.value.backStack.lastOrNull()?.id != fromEntryId) return
    _state.update { it.copy(errorMessage = message) }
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

  fun rejectNewPassword(message: String, password: String, fromEntryId: Int) {
    val current = _state.value
    if (current.newPassword.password != password) return
    _state.update {
      it.copy(newPassword = it.newPassword.copy(error = message), resetsWithCallersPassword = false)
    }
    val codeEntry = current.backStack.lastOrNull()?.takeIf { it.id == fromEntryId } ?: return
    val formIsOpen =
      current.backStack.any { it.destination is ReverificationDestination.NewPassword }
    val resetFactor = (codeEntry.destination as? ReverificationDestination.FactorEntry)?.factor
    val reason = passwordResetReason
    if (formIsOpen || resetFactor == null || reason == null) {
      navigateBack()
    } else {
      val askForAnother = entry(ReverificationDestination.NewPassword(resetFactor, reason))
      _state.update { it.copy(backStack = it.backStack.dropLast(1) + askForAnother) }
    }
  }

  private fun updateNewPasswordState(transform: (NewPasswordState) -> NewPasswordState) {
    _state.update { it.copy(newPassword = transform(it.newPassword)) }
  }

  /**
   * Runs [request] in this flow's scope rather than the calling screen's, so a success the server
   * has already counted still moves the flow on after its screen is popped. The server refuses
   * another attempt at a factor it has already verified (`InvalidActionForSessionReverification`),
   * so a dropped success would leave the user stuck.
   */
  suspend fun attemptOutlivingScreen(
    passwordReset: ReverificationResult.PasswordReset? = null,
    request: suspend (Session) -> ClerkResult<SessionVerification, ClerkErrorResponse>?,
  ): ClerkResult<SessionVerification, ClerkErrorResponse>? {
    val session = session ?: return null
    return viewModelScope
      .async {
        request(session)?.also {
          if (it is ClerkResult.Success) {
            if (passwordReset != null) this@ReverificationViewModel.passwordReset = passwordReset
            handle(it.value)
          }
        }
      }
      .await()
  }

  fun sendCodeIfNeeded(factor: Factor, stage: ReverificationStage, fromEntryId: Int): Boolean {
    val needed =
      factor.strategyType != Strategy.Totp && currentCodeChallenge != codeKey(factor, stage)
    if (needed) sendCode(factor, stage, fromEntryId)
    return needed
  }

  fun sendCode(factor: Factor, stage: ReverificationStage, fromEntryId: Int) {
    val session = session ?: return
    val key = codeKey(factor, stage)
    val generation = startChallenge(codeChallenge = key)
    viewModelScope.launch {
      val result = challengeOrder.withLock {
        if (challengeGeneration == generation) prepare(session, factor, stage) else null
      }
      if (result is ClerkResult.Failure) {
        ClerkLog.e("Failed to send a reverification code: ${result.errorMessage}")
        if (challengeGeneration == generation) {
          currentCodeChallenge = null
          showError(result.errorMessage, fromEntryId)
        }
      }
    }
  }

  fun forgetCodeChallenge() {
    startChallenge(codeChallenge = null)
  }

  private fun startChallenge(codeChallenge: String?): Int {
    currentCodeChallenge = codeChallenge
    return ++challengeGeneration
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

  private fun codeKey(factor: Factor, stage: ReverificationStage): String =
    listOf(verification?.id.orEmpty(), stage.name, factor.strategy, factor.safeIdentifier.orEmpty())
      .joinToString(":")

  private companion object {
    const val UNKNOWN_STATUS_MESSAGE = "Clerk returned a reverification status it doesn't know."
  }
}

private fun ReverificationUiState.withBackStack(
  freshNewPassword: NewPasswordState,
  backStack: List<ReverificationEntry>,
) =
  copy(
    backStack = backStack,
    newPassword =
      if (backStack.any { it.destination is ReverificationDestination.NewPassword }) newPassword
      else freshNewPassword,
  )
