package com.clerk.ui.reverification

import android.annotation.SuppressLint
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation3.runtime.NavEntry
import androidx.navigation3.ui.NavDisplay
import com.clerk.api.Clerk
import com.clerk.api.auth.types.Strategy
import com.clerk.api.session.SessionVerification
import com.clerk.telemetry.TelemetryEvents
import com.clerk.telemetry.telemetryPayload
import com.clerk.ui.R
import com.clerk.ui.auth.VerificationUiState
import com.clerk.ui.clerkTestTagsAsResourceIds
import com.clerk.ui.core.composition.LocalTelemetryCollector
import com.clerk.ui.core.composition.TelemetryProvider
import com.clerk.ui.core.footer.DevelopmentModeWarningBackground
import com.clerk.ui.core.footer.DevelopmentModeWarningBox
import com.clerk.ui.navigation.clerkNavigationForwardTransition
import com.clerk.ui.navigation.clerkNavigationPopTransition
import com.clerk.ui.navigation.rememberClerkNavEntryDecorators
import com.clerk.ui.signin.help.rememberEmailSupport
import com.clerk.ui.theme.ClerkMaterialTheme
import com.clerk.ui.theme.ClerkThemeOverrideProvider
import kotlinx.collections.immutable.toImmutableList

@Composable
internal fun ReverificationView(
  level: SessionVerification.Level,
  sessionId: String?,
  onVerified: (sessionId: String, result: ReverificationResult) -> Unit,
  onClose: () -> Unit,
  callerPasswordReset: ReverificationResult.PasswordReset? = null,
) {
  ClerkThemeOverrideProvider(clerkTheme = null) {
    ClerkMaterialTheme {
      TelemetryProvider {
        DevelopmentModeWarningBox(
          modifier =
            Modifier.fillMaxSize()
              .clerkTestTagsAsResourceIds()
              .background(ClerkMaterialTheme.colors.background),
          background = DevelopmentModeWarningBackground.White,
        ) {
          ReverificationContent(level, sessionId, callerPasswordReset, onVerified, onClose)
        }
      }
    }
  }
}

@Composable
@SuppressLint("ComposeViewModelForwarding")
private fun ReverificationContent(
  level: SessionVerification.Level,
  requestSessionId: String?,
  callerPasswordReset: ReverificationResult.PasswordReset?,
  onVerified: (sessionId: String, result: ReverificationResult) -> Unit,
  onClose: () -> Unit,
  viewModel: ReverificationViewModel = viewModel {
    ReverificationViewModel(level, requestSessionId, callerPasswordReset = callerPasswordReset)
  },
) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  val session by Clerk.sessionFlow.collectAsStateWithLifecycle()
  val snackbarHostState = remember { SnackbarHostState() }
  val telemetry = LocalTelemetryCollector.current
  val currentOnVerified by rememberUpdatedState(onVerified)
  val currentOnClose by rememberUpdatedState(onClose)

  LaunchedEffect(level) {
    telemetry.record(
      TelemetryEvents.viewDidAppear(
        viewName = "ReverificationView",
        payload = telemetryPayload("level" to level.value),
      )
    )
  }
  LaunchedEffect(session?.id, requestSessionId) {
    if (session?.id != requestSessionId) currentOnClose()
  }
  LaunchedEffect(state.errorMessage) {
    state.errorMessage?.let {
      snackbarHostState.showSnackbar(it)
      viewModel.clearError()
    }
  }
  val phase = state.phase
  LaunchedEffect(phase) {
    if (phase is ReverificationPhase.Complete) currentOnVerified(phase.sessionId, phase.result)
  }

  val chrome =
    ReverificationChrome(
      snackbarHostState = snackbarHostState,
      canGoBack = state.backStack.size > 1,
      onBack = { if (!viewModel.navigateBack()) onClose() },
      onClose = onClose,
    )
  when (phase) {
    ReverificationPhase.Starting,
    is ReverificationPhase.Complete -> Spinner()
    is ReverificationPhase.Failed -> ReverificationFailedScreen(chrome, phase.message)
    ReverificationPhase.Ready -> ReverificationNavigation(state, viewModel, chrome)
  }
}

@Composable
private fun Spinner() {
  Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
    CircularProgressIndicator(color = ClerkMaterialTheme.colors.primary)
  }
}

@Composable
@SuppressLint("ComposeViewModelForwarding")
private fun ReverificationNavigation(
  state: ReverificationUiState,
  viewModel: ReverificationViewModel,
  chrome: ReverificationChrome,
) {
  NavDisplay(
    backStack = state.backStack,
    entryDecorators = rememberClerkNavEntryDecorators(),
    transitionSpec = { clerkNavigationForwardTransition() },
    popTransitionSpec = { clerkNavigationPopTransition() },
    predictivePopTransitionSpec = { clerkNavigationPopTransition() },
    onBack = { viewModel.navigateBack() },
    entryProvider = { entry ->
      NavEntry(entry, contentKey = entry.id) {
        ReverificationDestinationView(it, viewModel, chrome)
      }
    },
  )
}

@Composable
@SuppressLint("ComposeViewModelForwarding")
private fun ReverificationDestinationView(
  entry: ReverificationEntry,
  viewModel: ReverificationViewModel,
  chrome: ReverificationChrome,
) {
  when (val destination = entry.destination) {
    is ReverificationDestination.FactorEntry -> FactorView(entry.id, destination, viewModel, chrome)
    is ReverificationDestination.AlternativeMethods ->
      ReverificationAlternativeMethodsScreen(
        chrome = chrome,
        factors =
          viewModel
            .alternativeFactors(destination.currentFactor, destination.stage)
            .toImmutableList(),
        onSelect = {
          viewModel.navigate(ReverificationDestination.FactorEntry(it, destination.stage))
        },
      )
    is ReverificationDestination.NewPassword -> NewPasswordView(destination, viewModel, chrome)
    ReverificationDestination.GetHelp -> {
      val emailSupport = rememberEmailSupport(chrome.snackbarHostState)
      val supportEmail = Clerk.supportEmail ?: stringResource(R.string.support_clerk_com)
      ReverificationGetHelpScreen(chrome, onEmailSupport = { emailSupport(supportEmail) })
    }
  }
}

@Composable
private fun NewPasswordView(
  destination: ReverificationDestination.NewPassword,
  viewModel: ReverificationViewModel,
  chrome: ReverificationChrome,
) {
  val state by viewModel.state.collectAsStateWithLifecycle()
  ReverificationNewPasswordScreen(
    chrome = chrome,
    reason = destination.reason,
    newPassword = state.newPassword.password,
    confirmNewPassword = state.newPassword.confirmation,
    signOutOfOtherSessions = state.newPassword.signOutOfOtherSessions,
    showsSignOutOfOtherSessions = !viewModel.callerChoseNewPassword,
    error = state.newPassword.error,
    onNewPasswordChange = viewModel::updateNewPassword,
    onConfirmNewPasswordChange = viewModel::updateNewPasswordConfirmation,
    onSignOutOfOtherSessionsChange = viewModel::updateSignOutOfOtherSessions,
    onContinue = {
      viewModel.navigate(
        ReverificationDestination.FactorEntry(
          destination.resetFactor,
          ReverificationStage.FIRST_FACTOR,
        )
      )
    },
  )
}

@Composable
@SuppressLint("ComposeViewModelForwarding")
private fun FactorView(
  entryId: Int,
  destination: ReverificationDestination.FactorEntry,
  flow: ReverificationViewModel,
  chrome: ReverificationChrome,
  screen: ReverificationFactorViewModel = viewModel {
    ReverificationFactorViewModel(flow, entryId, destination.factor, destination.stage)
  },
) {
  val (factor, stage) = destination
  val state by screen.state.collectAsStateWithLifecycle()
  val onUseAnotherMethod = {
    flow.navigate(ReverificationDestination.AlternativeMethods(factor, stage))
  }
    .takeIf { !factor.isResetPasswordFactor && flow.alternativeFactors(factor, stage).any() }
  when (factor.strategyType) {
    Strategy.Password -> PasswordFactorView(state, screen, flow, chrome, onUseAnotherMethod)
    Strategy.Passkey -> {
      LaunchedEffect(Unit) { screen.attemptAutomatically() }
      ReverificationPasskeyScreen(
        chrome = chrome,
        isLoading = state.isLoading,
        onContinue = screen::verifyWithCredential,
        onUseAnotherMethod = onUseAnotherMethod,
      )
    }
    Strategy.TrustedDevice -> {
      LaunchedEffect(Unit) { screen.attemptAutomatically() }
      ReverificationBiometricScreen(
        chrome = chrome,
        isLoading = state.isLoading,
        onContinue = screen::verifyWithCredential,
        onUseAnotherMethod = onUseAnotherMethod,
      )
    }
    Strategy.BackupCode ->
      ReverificationBackupCodeScreen(
        chrome = chrome,
        code = state.input,
        state = state,
        onCodeChange = screen::updateInput,
        onSubmit = screen::verifyBackupCode,
        onUseAnotherMethod = onUseAnotherMethod,
      )
    else -> {
      LaunchedEffect(Unit) { screen.sendCodeIfNeeded() }
      ReverificationCodeScreen(
        chrome = chrome,
        factor = factor,
        codeState = state.codeState,
        savesNewPassword = factor.isResetPasswordFactor && flow.callerChoseNewPassword,
        onCodeChange = { code ->
          if (state.codeState == VerificationUiState.IncorrectCode) screen.resetCodeState()
          if (code.length == CODE_LENGTH) screen.verifyCode(code)
        },
        onResend = screen::resendCode,
        onUseAnotherMethod = onUseAnotherMethod,
      )
    }
  }
}

@Composable
@SuppressLint("ComposeViewModelForwarding")
private fun PasswordFactorView(
  state: ReverificationScreenState,
  screen: ReverificationFactorViewModel,
  flow: ReverificationViewModel,
  chrome: ReverificationChrome,
  onUseAnotherMethod: (() -> Unit)?,
) {
  val flowState by flow.state.collectAsStateWithLifecycle()
  val resetFactor = flow.resetPasswordFactor
  val reason = state.passwordResetReason
  ReverificationPasswordScreen(
    chrome = chrome,
    password = state.input,
    state = state,
    onPasswordChange = screen::updateInput,
    onSubmit = screen::verifyPassword,
    onResetPassword =
      if (resetFactor != null && reason != null) {
        { flow.startPasswordReset(resetFactor, reason) }
      } else {
        null
      },
    onUseAnotherMethod = onUseAnotherMethod,
    savesNewPasswordWith = resetFactor?.takeIf { flowState.resetsWithCallersPassword },
  )
}

private const val CODE_LENGTH = 6
